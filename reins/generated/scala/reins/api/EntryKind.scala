import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package reins.api {
  sealed trait EntryKind
  
  object EntryKind extends BaboonEnum[EntryKind] {
    case object User extends EntryKind
    case object Assistant extends EntryKind
    case object Thinking extends EntryKind
    case object Call extends EntryKind
    case object Output extends EntryKind
    case object Note extends EntryKind
    
    def parse(s: String): Option[EntryKind] = {
      s match {
        case "User" => Some(User)
        case "Assistant" => Some(Assistant)
        case "Thinking" => Some(Thinking)
        case "Call" => Some(Call)
        case "Output" => Some(Output)
        case "Note" => Some(Note)
        case _ => None
      }
    }
    
    def all: List[EntryKind] = List(
      User,
      Assistant,
      Thinking,
      Call,
      Output,
      Note
    ) 
  }
  
  object EntryKind_JsonCodec extends BaboonJsonCodec.Base[EntryKind, BaboonJsonCodec[EntryKind]] {
    def encode(ctx: BaboonCodecContext, value: EntryKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EntryKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          EntryKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EntryKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EntryKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#EntryKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EntryKind]] = Lazy(EntryKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EntryKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EntryKind] = LazyInstance.value
  }
  
  
  object EntryKind_UEBACodec extends BaboonBinCodec.Base[EntryKind, BaboonBinCodec[EntryKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: EntryKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case EntryKind.User => writer.writeByte(0)
        case EntryKind.Assistant => writer.writeByte(1)
        case EntryKind.Thinking => writer.writeByte(2)
        case EntryKind.Call => writer.writeByte(3)
        case EntryKind.Output => writer.writeByte(4)
        case EntryKind.Note => writer.writeByte(5)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, EntryKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(EntryKind.User)
        case 1 => Right(EntryKind.Assistant)
        case 2 => Right(EntryKind.Thinking)
        case 3 => Right(EntryKind.Call)
        case 4 => Right(EntryKind.Output)
        case 5 => Right(EntryKind.Note)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to EntryKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#EntryKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[EntryKind]] = Lazy(EntryKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[EntryKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[EntryKind] = LazyInstance.value
  }
}