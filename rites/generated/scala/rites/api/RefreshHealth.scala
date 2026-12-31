import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonBinCodecIndexed, BaboonCodecContext, BaboonEnum, LEDataInputStream, LEDataOutputStream, Lazy}

package rites.api {
  sealed trait RefreshHealth
  
  object RefreshHealth extends BaboonEnum[RefreshHealth] {
    case object Healthy extends RefreshHealth
    case object Due extends RefreshHealth
    case object Uncertain extends RefreshHealth
    case object Failed extends RefreshHealth
    
    def parse(s: String): Option[RefreshHealth] = {
      s match {
        case "Healthy" => Some(Healthy)
        case "Due" => Some(Due)
        case "Uncertain" => Some(Uncertain)
        case "Failed" => Some(Failed)
        case _ => None
      }
    }
    
    def all: List[RefreshHealth] = List(
      Healthy,
      Due,
      Uncertain,
      Failed
    ) 
  }
  
  object RefreshHealth_JsonCodec extends BaboonJsonCodec.Base[RefreshHealth, BaboonJsonCodec[RefreshHealth]] {
    def encode(ctx: BaboonCodecContext, value: RefreshHealth): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      Json.fromString(value.toString)
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, RefreshHealth] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asString match {
        case Some(str) =>
          RefreshHealth.parse(str.trim) match {
            case Some(result) => Right(result)
            case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RefreshHealth: no matching value"))
          }
        case None => Left(new IllegalArgumentException(s"Cannot decode $wire to RefreshHealth: string expected"))
      }
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "rites.api"
    
    def baboonTypeIdentifier: String = "rites.api/:#RefreshHealth"
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[RefreshHealth]] = Lazy(RefreshHealth_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[RefreshHealth]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[RefreshHealth] = LazyInstance.value
  }
  
  
  object RefreshHealth_UEBACodec extends BaboonBinCodec.Base[RefreshHealth, BaboonBinCodec[RefreshHealth]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: RefreshHealth): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case RefreshHealth.Healthy => writer.writeByte(0)
        case RefreshHealth.Due => writer.writeByte(1)
        case RefreshHealth.Uncertain => writer.writeByte(2)
        case RefreshHealth.Failed => writer.writeByte(3)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, RefreshHealth] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte()
      
      asByte match {
        case 0 => Right(RefreshHealth.Healthy)
        case 1 => Right(RefreshHealth.Due)
        case 2 => Right(RefreshHealth.Uncertain)
        case 3 => Right(RefreshHealth.Failed)
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to RefreshHealth: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = "0.2.0"
    
    def baboonDomainIdentifier: String = "rites.api"
    
    def baboonTypeIdentifier: String = "rites.api/:#RefreshHealth"
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[RefreshHealth]] = Lazy(RefreshHealth_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[RefreshHealth]] = cachedLazyInstance
    override def instance: BaboonBinCodec[RefreshHealth] = LazyInstance.value
  }
}