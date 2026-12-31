import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait DefinitionKind
  
  object DefinitionKind extends BaboonEnum[DefinitionKind] {
    case object Outcome extends DefinitionKind
    case object Constraint extends DefinitionKind
    case object Task extends DefinitionKind
    case object Statement extends DefinitionKind
    case object Hypothesis extends DefinitionKind
    case object Defect extends DefinitionKind
    case object Question extends DefinitionKind
    case object Decision extends DefinitionKind
    case object Review extends DefinitionKind
    case object Source extends DefinitionKind
    case object Artifact extends DefinitionKind
    case object Conflict extends DefinitionKind
    
    def parse(s: String): Option[DefinitionKind] = {
      s match {
        case "Outcome" => Some(Outcome)
        case "Constraint" => Some(Constraint)
        case "Task" => Some(Task)
        case "Statement" => Some(Statement)
        case "Hypothesis" => Some(Hypothesis)
        case "Defect" => Some(Defect)
        case "Question" => Some(Question)
        case "Decision" => Some(Decision)
        case "Review" => Some(Review)
        case "Source" => Some(Source)
        case "Artifact" => Some(Artifact)
        case "Conflict" => Some(Conflict)
        case _ => None
      }
    }
    
    def all: List[DefinitionKind] = List(
      Outcome,
      Constraint,
      Task,
      Statement,
      Hypothesis,
      Defect,
      Question,
      Decision,
      Review,
      Source,
      Artifact,
      Conflict
    ) 
  }
  
  object DefinitionKind_JsonCodec extends BaboonJsonCodec.Base[DefinitionKind, BaboonJsonCodec[DefinitionKind]] {
    def encode(ctx: BaboonCodecContext, value: DefinitionKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, DefinitionKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          DefinitionKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to DefinitionKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to DefinitionKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#DefinitionKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[DefinitionKind]] = Lazy(DefinitionKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[DefinitionKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[DefinitionKind] = LazyInstance.value
  }
  
  
  object DefinitionKind_UEBACodec extends BaboonBinCodec.Base[DefinitionKind, BaboonBinCodec[DefinitionKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: DefinitionKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case DefinitionKind.Outcome => writer.writeByte(0)
        case DefinitionKind.Constraint => writer.writeByte(1)
        case DefinitionKind.Task => writer.writeByte(2)
        case DefinitionKind.Statement => writer.writeByte(3)
        case DefinitionKind.Hypothesis => writer.writeByte(4)
        case DefinitionKind.Defect => writer.writeByte(5)
        case DefinitionKind.Question => writer.writeByte(6)
        case DefinitionKind.Decision => writer.writeByte(7)
        case DefinitionKind.Review => writer.writeByte(8)
        case DefinitionKind.Source => writer.writeByte(9)
        case DefinitionKind.Artifact => writer.writeByte(10)
        case DefinitionKind.Conflict => writer.writeByte(11)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, DefinitionKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(DefinitionKind.Outcome)
        case 1 => Right(DefinitionKind.Constraint)
        case 2 => Right(DefinitionKind.Task)
        case 3 => Right(DefinitionKind.Statement)
        case 4 => Right(DefinitionKind.Hypothesis)
        case 5 => Right(DefinitionKind.Defect)
        case 6 => Right(DefinitionKind.Question)
        case 7 => Right(DefinitionKind.Decision)
        case 8 => Right(DefinitionKind.Review)
        case 9 => Right(DefinitionKind.Source)
        case 10 => Right(DefinitionKind.Artifact)
        case 11 => Right(DefinitionKind.Conflict)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to DefinitionKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#DefinitionKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[DefinitionKind]] = Lazy(DefinitionKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[DefinitionKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[DefinitionKind] = LazyInstance.value
  }
}