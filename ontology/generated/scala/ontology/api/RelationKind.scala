import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package ontology.api {
  sealed trait RelationKind
  
  object RelationKind extends BaboonEnum[RelationKind] {
    case object Quotes extends RelationKind
    case object Interprets extends RelationKind
    case object Infers extends RelationKind
    case object Assumes extends RelationKind
    case object Supports extends RelationKind
    case object Challenges extends RelationKind
    case object Adopts extends RelationKind
    case object Chooses extends RelationKind
    case object Delegates extends RelationKind
    case object Supersedes extends RelationKind
    case object Withdraws extends RelationKind
    case object ContributesTo extends RelationKind
    case object DependsOn extends RelationKind
    case object Requires extends RelationKind
    case object Decomposes extends RelationKind
    case object AssignedTo extends RelationKind
    case object PlannedOutput extends RelationKind
    case object Produced extends RelationKind
    case object Answers extends RelationKind
    case object Assesses extends RelationKind
    case object UsesAssessment extends RelationKind
    
    def parse(s: String): Option[RelationKind] = {
      s match {
        case "Quotes" => Some(Quotes)
        case "Interprets" => Some(Interprets)
        case "Infers" => Some(Infers)
        case "Assumes" => Some(Assumes)
        case "Supports" => Some(Supports)
        case "Challenges" => Some(Challenges)
        case "Adopts" => Some(Adopts)
        case "Chooses" => Some(Chooses)
        case "Delegates" => Some(Delegates)
        case "Supersedes" => Some(Supersedes)
        case "Withdraws" => Some(Withdraws)
        case "ContributesTo" => Some(ContributesTo)
        case "DependsOn" => Some(DependsOn)
        case "Requires" => Some(Requires)
        case "Decomposes" => Some(Decomposes)
        case "AssignedTo" => Some(AssignedTo)
        case "PlannedOutput" => Some(PlannedOutput)
        case "Produced" => Some(Produced)
        case "Answers" => Some(Answers)
        case "Assesses" => Some(Assesses)
        case "UsesAssessment" => Some(UsesAssessment)
        case _ => None
      }
    }
    
    def all: List[RelationKind] = List(
      Quotes,
      Interprets,
      Infers,
      Assumes,
      Supports,
      Challenges,
      Adopts,
      Chooses,
      Delegates,
      Supersedes,
      Withdraws,
      ContributesTo,
      DependsOn,
      Requires,
      Decomposes,
      AssignedTo,
      PlannedOutput,
      Produced,
      Answers,
      Assesses,
      UsesAssessment
    ) 
  }
  
  object RelationKind_JsonCodec extends BaboonJsonCodec.Base[RelationKind, BaboonJsonCodec[RelationKind]] {
    def encode(ctx: BaboonCodecContext, value: RelationKind): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RelationKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          RelationKind.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RelationKind: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RelationKind: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#RelationKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RelationKind]] = Lazy(RelationKind_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RelationKind]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RelationKind] = LazyInstance.value
  }
  
  
  object RelationKind_UEBACodec extends BaboonBinCodec.Base[RelationKind, BaboonBinCodec[RelationKind]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RelationKind): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case RelationKind.Quotes => writer.writeByte(0)
        case RelationKind.Interprets => writer.writeByte(1)
        case RelationKind.Infers => writer.writeByte(2)
        case RelationKind.Assumes => writer.writeByte(3)
        case RelationKind.Supports => writer.writeByte(4)
        case RelationKind.Challenges => writer.writeByte(5)
        case RelationKind.Adopts => writer.writeByte(6)
        case RelationKind.Chooses => writer.writeByte(7)
        case RelationKind.Delegates => writer.writeByte(8)
        case RelationKind.Supersedes => writer.writeByte(9)
        case RelationKind.Withdraws => writer.writeByte(10)
        case RelationKind.ContributesTo => writer.writeByte(11)
        case RelationKind.DependsOn => writer.writeByte(12)
        case RelationKind.Requires => writer.writeByte(13)
        case RelationKind.Decomposes => writer.writeByte(14)
        case RelationKind.AssignedTo => writer.writeByte(15)
        case RelationKind.PlannedOutput => writer.writeByte(16)
        case RelationKind.Produced => writer.writeByte(17)
        case RelationKind.Answers => writer.writeByte(18)
        case RelationKind.Assesses => writer.writeByte(19)
        case RelationKind.UsesAssessment => writer.writeByte(20)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RelationKind] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(RelationKind.Quotes)
        case 1 => Right(RelationKind.Interprets)
        case 2 => Right(RelationKind.Infers)
        case 3 => Right(RelationKind.Assumes)
        case 4 => Right(RelationKind.Supports)
        case 5 => Right(RelationKind.Challenges)
        case 6 => Right(RelationKind.Adopts)
        case 7 => Right(RelationKind.Chooses)
        case 8 => Right(RelationKind.Delegates)
        case 9 => Right(RelationKind.Supersedes)
        case 10 => Right(RelationKind.Withdraws)
        case 11 => Right(RelationKind.ContributesTo)
        case 12 => Right(RelationKind.DependsOn)
        case 13 => Right(RelationKind.Requires)
        case 14 => Right(RelationKind.Decomposes)
        case 15 => Right(RelationKind.AssignedTo)
        case 16 => Right(RelationKind.PlannedOutput)
        case 17 => Right(RelationKind.Produced)
        case 18 => Right(RelationKind.Answers)
        case 19 => Right(RelationKind.Assesses)
        case 20 => Right(RelationKind.UsesAssessment)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to RelationKind: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "ontology.api"
    
    def baboonTypeIdentifier: String = "ontology.api/:#RelationKind"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RelationKind]] = Lazy(RelationKind_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RelationKind]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RelationKind] = LazyInstance.value
  }
}