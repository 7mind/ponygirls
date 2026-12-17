import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}

import io.circe.Decoder.decodeString

package reins.api {
  sealed trait NetworkRequest extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = NetworkRequest.baboonDomainVersion
    override def baboonDomainIdentifier: String = NetworkRequest.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = NetworkRequest.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = NetworkRequest.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = NetworkRequest.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = NetworkRequest.baboonMinReaderVersions
  }
  
  object NetworkRequest {
    final case class Status(
      
    ) extends NetworkRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = NetworkRequest.Status.baboonDomainVersion
      override def baboonDomainIdentifier: String = NetworkRequest.Status.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = NetworkRequest.Status.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = NetworkRequest.Status.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = NetworkRequest.Status.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = NetworkRequest.Status.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = NetworkRequest.Status.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Status.baboonAdtType
    }
    
    object Status {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#NetworkRequest]#Status"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#NetworkRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.getClass
      def codecJson: BaboonJsonCodec[NetworkRequest.Status] = NetworkRequest.Status_JsonCodec.instance
    }
    
    object Status_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[NetworkRequest.Status, BaboonJsonCodec[NetworkRequest.Status]] {
      def encode(ctx: BaboonCodecContext, value: NetworkRequest.Status): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkRequest.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(NetworkRequest.Status())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Status: object expected"))
        }
      }
    
      def baboonDomainVersion: String = NetworkRequest.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Status]] = Lazy(NetworkRequest.Status_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Status]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[NetworkRequest.Status] = LazyInstance.value
    }
    
    
    final case class Connect(
      authKey: String
    ) extends NetworkRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = NetworkRequest.Connect.baboonDomainVersion
      override def baboonDomainIdentifier: String = NetworkRequest.Connect.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = NetworkRequest.Connect.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = NetworkRequest.Connect.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = NetworkRequest.Connect.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = NetworkRequest.Connect.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = NetworkRequest.Connect.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Connect.baboonAdtType
    }
    
    object Connect {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#NetworkRequest]#Connect"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#NetworkRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.getClass
      def codecJson: BaboonJsonCodec[NetworkRequest.Connect] = NetworkRequest.Connect_JsonCodec.instance
    }
    
    object Connect_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[NetworkRequest.Connect, BaboonJsonCodec[NetworkRequest.Connect]] {
      def encode(ctx: BaboonCodecContext, value: NetworkRequest.Connect): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "authKey" -> Json.fromString(value.authKey)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkRequest.Connect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              authKey <- getField(jsonObject, "authKey").flatMap(v => decodeString(v.hcursor))
            } yield NetworkRequest.Connect(authKey)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Connect: object expected"))
        }
      }
    
      def baboonDomainVersion: String = NetworkRequest.Connect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Connect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Connect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Connect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Connect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Connect]] = Lazy(NetworkRequest.Connect_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Connect]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[NetworkRequest.Connect] = LazyInstance.value
    }
    
    
    final case class Disconnect(
      
    ) extends NetworkRequest with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = NetworkRequest.Disconnect.baboonDomainVersion
      override def baboonDomainIdentifier: String = NetworkRequest.Disconnect.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = NetworkRequest.Disconnect.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = NetworkRequest.Disconnect.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = NetworkRequest.Disconnect.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = NetworkRequest.Disconnect.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = NetworkRequest.Disconnect.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Disconnect.baboonAdtType
    }
    
    object Disconnect {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#NetworkRequest]#Disconnect"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#NetworkRequest"
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.getClass
      def codecJson: BaboonJsonCodec[NetworkRequest.Disconnect] = NetworkRequest.Disconnect_JsonCodec.instance
    }
    
    object Disconnect_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[NetworkRequest.Disconnect, BaboonJsonCodec[NetworkRequest.Disconnect]] {
      def encode(ctx: BaboonCodecContext, value: NetworkRequest.Disconnect): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkRequest.Disconnect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(NetworkRequest.Disconnect())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Disconnect: object expected"))
        }
      }
    
      def baboonDomainVersion: String = NetworkRequest.Disconnect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Disconnect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Disconnect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Disconnect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Disconnect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Disconnect]] = Lazy(NetworkRequest.Disconnect_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkRequest.Disconnect]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[NetworkRequest.Disconnect] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#NetworkRequest"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[NetworkRequest] = NetworkRequest_JsonCodec.instance
  }
  
  object NetworkRequest_JsonCodec extends BaboonJsonCodec.BaseGenerated[NetworkRequest, BaboonJsonCodec[NetworkRequest]] {
    def encode(ctx: BaboonCodecContext, value: NetworkRequest): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case status: NetworkRequest.Status => Json.obj("Status" -> NetworkRequest.Status_JsonCodec.instance.encode(ctx, status))
        
        case connect: NetworkRequest.Connect => Json.obj("Connect" -> NetworkRequest.Connect_JsonCodec.instance.encode(ctx, connect))
        
        case disconnect: NetworkRequest.Disconnect => Json.obj("Disconnect" -> NetworkRequest.Disconnect_JsonCodec.instance.encode(ctx, disconnect))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, NetworkRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Status" =>
                  NetworkRequest.Status_JsonCodec.instance.decode(ctx, json)
                
                case "Connect" =>
                  NetworkRequest.Connect_JsonCodec.instance.decode(ctx, json)
                
                case "Disconnect" =>
                  NetworkRequest.Disconnect_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkRequest: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkRequest: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to NetworkRequest: object expected"))
      }
    }
  
    def baboonDomainVersion: String = NetworkRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = NetworkRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = NetworkRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[NetworkRequest]] = Lazy(NetworkRequest_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[NetworkRequest]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[NetworkRequest] = LazyInstance.value
  }
}