import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait ArtifactKind
  
  object ArtifactKind extends BaboonEnum[ArtifactKind] {
    case object File extends ArtifactKind
    case object Directory extends ArtifactKind
    
    def parse(s: String): Option[ArtifactKind] = {
      s match {
        case "File" => Some(File)
        case "Directory" => Some(Directory)
        case _ => None
      }
    }
    
    def all: List[ArtifactKind] = List(
      File,
      Directory
    ) 
  }
  
  object ArtifactKind_JsonCodec extends BaboonJsonCodec.Base[ArtifactKind, BaboonJsonCodec[ArtifactKind]] {
    def encode(ctx: BaboonCodecContext, value: ArtifactKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ArtifactKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ArtifactKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArtifactKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ArtifactKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ArtifactKind]] = Lazy(ArtifactKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ArtifactKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ArtifactKind] = LazyInstance.value
  }
  
  
  object ArtifactKind_UEBACodec extends BaboonBinCodec.Base[ArtifactKind, BaboonBinCodec[ArtifactKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ArtifactKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ArtifactKind.File => writer.writeByte(0)
        case ArtifactKind.Directory => writer.writeByte(1)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ArtifactKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ArtifactKind.File)
        case 1 => Right(ArtifactKind.Directory)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ArtifactKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#ArtifactKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ArtifactKind]] = Lazy(ArtifactKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ArtifactKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ArtifactKind] = LazyInstance.value
  }
}