import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait IndexingFailureStage
  
  object IndexingFailureStage extends BaboonEnum[IndexingFailureStage] {
    case object Annotation extends IndexingFailureStage
    case object Embedding extends IndexingFailureStage
    case object Publication extends IndexingFailureStage
    
    def parse(s: String): Option[IndexingFailureStage] = {
      s match {
        case "Annotation" => Some(Annotation)
        case "Embedding" => Some(Embedding)
        case "Publication" => Some(Publication)
        case _ => None
      }
    }
    
    def all: List[IndexingFailureStage] = List(
      Annotation,
      Embedding,
      Publication
    ) 
  }
  
  object IndexingFailureStage_JsonCodec extends BaboonJsonCodec.Base[IndexingFailureStage, BaboonJsonCodec[IndexingFailureStage]] {
    def encode(ctx: BaboonCodecContext, value: IndexingFailureStage): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, IndexingFailureStage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          IndexingFailureStage.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to IndexingFailureStage: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to IndexingFailureStage: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingFailureStage"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[IndexingFailureStage]] = Lazy(IndexingFailureStage_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[IndexingFailureStage]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[IndexingFailureStage] = LazyInstance.value
  }
  
  
  object IndexingFailureStage_UEBACodec extends BaboonBinCodec.Base[IndexingFailureStage, BaboonBinCodec[IndexingFailureStage]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: IndexingFailureStage): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case IndexingFailureStage.Annotation => writer.writeByte(0)
        case IndexingFailureStage.Embedding => writer.writeByte(1)
        case IndexingFailureStage.Publication => writer.writeByte(2)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, IndexingFailureStage] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(IndexingFailureStage.Annotation)
        case 1 => Right(IndexingFailureStage.Embedding)
        case 2 => Right(IndexingFailureStage.Publication)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to IndexingFailureStage: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#IndexingFailureStage"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[IndexingFailureStage]] = Lazy(IndexingFailureStage_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[IndexingFailureStage]] = cachedLazyInstance
    override def instance: BaboonBinCodec[IndexingFailureStage] = LazyInstance.value
  }
}