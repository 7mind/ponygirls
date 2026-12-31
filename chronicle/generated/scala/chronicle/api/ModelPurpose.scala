import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package chronicle.api {
  sealed trait ModelPurpose
  
  object ModelPurpose extends BaboonEnum[ModelPurpose] {
    case object Annotation extends ModelPurpose
    case object DocumentEmbedding extends ModelPurpose
    case object QueryEmbedding extends ModelPurpose
    case object McpTest extends ModelPurpose
    
    def parse(s: String): Option[ModelPurpose] = {
      s match {
        case "Annotation" => Some(Annotation)
        case "DocumentEmbedding" => Some(DocumentEmbedding)
        case "QueryEmbedding" => Some(QueryEmbedding)
        case "McpTest" => Some(McpTest)
        case _ => None
      }
    }
    
    def all: List[ModelPurpose] = List(
      Annotation,
      DocumentEmbedding,
      QueryEmbedding,
      McpTest
    ) 
  }
  
  object ModelPurpose_JsonCodec extends BaboonJsonCodec.Base[ModelPurpose, BaboonJsonCodec[ModelPurpose]] {
    def encode(ctx: BaboonCodecContext, value: ModelPurpose): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ModelPurpose] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          ModelPurpose.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ModelPurpose: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to ModelPurpose: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelPurpose"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ModelPurpose]] = Lazy(ModelPurpose_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ModelPurpose]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ModelPurpose] = LazyInstance.value
  }
  
  
  object ModelPurpose_UEBACodec extends BaboonBinCodec.Base[ModelPurpose, BaboonBinCodec[ModelPurpose]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: ModelPurpose): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case ModelPurpose.Annotation => writer.writeByte(0)
        case ModelPurpose.DocumentEmbedding => writer.writeByte(1)
        case ModelPurpose.QueryEmbedding => writer.writeByte(2)
        case ModelPurpose.McpTest => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, ModelPurpose] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(ModelPurpose.Annotation)
        case 1 => Right(ModelPurpose.DocumentEmbedding)
        case 2 => Right(ModelPurpose.QueryEmbedding)
        case 3 => Right(ModelPurpose.McpTest)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to ModelPurpose: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "1.9.0"
    
    def baboonDomainIdentifier: String = "chronicle.api"
    
    def baboonTypeIdentifier: String = "chronicle.api/:#ModelPurpose"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[ModelPurpose]] = Lazy(ModelPurpose_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[ModelPurpose]] = cachedLazyInstance
    override def instance: BaboonBinCodec[ModelPurpose] = LazyInstance.value
  }
}