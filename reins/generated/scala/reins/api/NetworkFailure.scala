import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package reins.api {
  sealed trait NetworkFailure
  
  object NetworkFailure extends BaboonEnum[NetworkFailure] {
    case object Unreachable extends NetworkFailure
    case object Refused extends NetworkFailure
    case object ApprovalPending extends NetworkFailure
    case object MagicDnsOff extends NetworkFailure
    case object HttpsOff extends NetworkFailure
    case object NodeInvalid extends NetworkFailure
    case object Timeout extends NetworkFailure
    case object Internal extends NetworkFailure
    
    def parse(s: String): Option[NetworkFailure] = {
      s match {
        case "Unreachable" => Some(Unreachable)
        case "Refused" => Some(Refused)
        case "ApprovalPending" => Some(ApprovalPending)
        case "MagicDnsOff" => Some(MagicDnsOff)
        case "HttpsOff" => Some(HttpsOff)
        case "NodeInvalid" => Some(NodeInvalid)
        case "Timeout" => Some(Timeout)
        case "Internal" => Some(Internal)
        case _ => None
      }
    }
    
    def all: List[NetworkFailure] = List(
      Unreachable,
      Refused,
      ApprovalPending,
      MagicDnsOff,
      HttpsOff,
      NodeInvalid,
      Timeout,
      Internal
    ) 
  }
  
  object NetworkFailure_JsonCodec extends BaboonJsonCodec.Base[NetworkFailure, BaboonJsonCodec[NetworkFailure]] {
    def encode(ctx: BaboonCodecContext, value: NetworkFailure): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkFailure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          NetworkFailure.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkFailure: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkFailure: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkFailure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkFailure]] = Lazy(NetworkFailure_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkFailure]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkFailure] = LazyInstance.value
  }
  
  
  object NetworkFailure_UEBACodec extends BaboonBinCodec.Base[NetworkFailure, BaboonBinCodec[NetworkFailure]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkFailure): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case NetworkFailure.Unreachable => writer.writeByte(0)
        case NetworkFailure.Refused => writer.writeByte(1)
        case NetworkFailure.ApprovalPending => writer.writeByte(2)
        case NetworkFailure.MagicDnsOff => writer.writeByte(3)
        case NetworkFailure.HttpsOff => writer.writeByte(4)
        case NetworkFailure.NodeInvalid => writer.writeByte(5)
        case NetworkFailure.Timeout => writer.writeByte(6)
        case NetworkFailure.Internal => writer.writeByte(7)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkFailure] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(NetworkFailure.Unreachable)
        case 1 => Right(NetworkFailure.Refused)
        case 2 => Right(NetworkFailure.ApprovalPending)
        case 3 => Right(NetworkFailure.MagicDnsOff)
        case 4 => Right(NetworkFailure.HttpsOff)
        case 5 => Right(NetworkFailure.NodeInvalid)
        case 6 => Right(NetworkFailure.Timeout)
        case 7 => Right(NetworkFailure.Internal)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to NetworkFailure: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.1.0"
    
    def baboonDomainIdentifier: String = "reins.api"
    
    def baboonTypeIdentifier: String = "reins.api/:#NetworkFailure"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkFailure]] = Lazy(NetworkFailure_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkFailure]] = cachedLazyInstance
    override def instance: BaboonBinCodec[NetworkFailure] = LazyInstance.value
  }
}