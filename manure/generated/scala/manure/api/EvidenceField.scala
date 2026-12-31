import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package manure.api {
  sealed trait EvidenceField
  
  object EvidenceField extends BaboonEnum[EvidenceField] {
    case object Name extends EvidenceField
    case object ManifestPath extends EvidenceField
    case object Tag extends EvidenceField
    case object Hostname extends EvidenceField
    case object ProjectPath extends EvidenceField
    
    def parse(s: String): Option[EvidenceField] = {
      s match {
        case "Name" => Some(Name)
        case "ManifestPath" => Some(ManifestPath)
        case "Tag" => Some(Tag)
        case "Hostname" => Some(Hostname)
        case "ProjectPath" => Some(ProjectPath)
        case _ => None
      }
    }
    
    def all: List[EvidenceField] = List(
      Name,
      ManifestPath,
      Tag,
      Hostname,
      ProjectPath
    ) 
  }
  
  object EvidenceField_JsonCodec extends BaboonJsonCodec.Base[EvidenceField, BaboonJsonCodec[EvidenceField]] {
    def encode(ctx: BaboonCodecContext, value: EvidenceField): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, EvidenceField] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          EvidenceField.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EvidenceField: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to EvidenceField: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#EvidenceField"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[EvidenceField]] = Lazy(EvidenceField_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[EvidenceField]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[EvidenceField] = LazyInstance.value
  }
  
  
  object EvidenceField_UEBACodec extends BaboonBinCodec.Base[EvidenceField, BaboonBinCodec[EvidenceField]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: EvidenceField): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case EvidenceField.Name => writer.writeByte(0)
        case EvidenceField.ManifestPath => writer.writeByte(1)
        case EvidenceField.Tag => writer.writeByte(2)
        case EvidenceField.Hostname => writer.writeByte(3)
        case EvidenceField.ProjectPath => writer.writeByte(4)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, EvidenceField] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(EvidenceField.Name)
        case 1 => Right(EvidenceField.ManifestPath)
        case 2 => Right(EvidenceField.Tag)
        case 3 => Right(EvidenceField.Hostname)
        case 4 => Right(EvidenceField.ProjectPath)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to EvidenceField: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.0.0"
    
    def baboonDomainIdentifier: String = "manure.api"
    
    def baboonTypeIdentifier: String = "manure.api/:#EvidenceField"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[EvidenceField]] = Lazy(EvidenceField_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[EvidenceField]] = cachedLazyInstance
    override def instance: BaboonBinCodec[EvidenceField] = LazyInstance.value
  }
}