import scala.util.Try
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream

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
      def codecUeba: BaboonBinCodec[NetworkRequest.Status] = NetworkRequest.Status_UEBACodec.instance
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
    
    
    object Status_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[NetworkRequest.Status, BaboonBinCodec[NetworkRequest.Status]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkRequest.Status): Unit = {
        if (this ne LazyInstance.value) {
          LazyInstance.value.encode(ctx, writer, value)
          return
        }
        
        var header: Byte = 0b0000000;
        
        if (ctx.useIndices) {
          header = (header | 0b0000001).toByte
          writer.writeByte(header.toInt)
          val writeMemoryStream = new ByteArrayOutputStream()
          try  {
            val fakeWriter = new LEDataOutputStream(writeMemoryStream)
            try {
              
            } finally {
              fakeWriter.close()
            }
            writeMemoryStream.flush()
            writer.write(writeMemoryStream.toByteArray)
          } finally {
              writeMemoryStream.close()
          }
        } else {
          writer.writeByte(header.toInt)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkRequest.Status] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            NetworkRequest.Status(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = NetworkRequest.Status.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Status.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Status.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Status.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Status.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Status]] = Lazy(NetworkRequest.Status_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Status]] = cachedLazyInstance
      override def instance: BaboonBinCodec[NetworkRequest.Status] = LazyInstance.value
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
      def codecUeba: BaboonBinCodec[NetworkRequest.Connect] = NetworkRequest.Connect_UEBACodec.instance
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
    
    
    object Connect_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[NetworkRequest.Connect, BaboonBinCodec[NetworkRequest.Connect]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkRequest.Connect): Unit = {
        if (this ne LazyInstance.value) {
          LazyInstance.value.encode(ctx, writer, value)
          return
        }
        
        var header: Byte = 0b0000000;
        
        if (ctx.useIndices) {
          header = (header | 0b0000001).toByte
          writer.writeByte(header.toInt)
          val writeMemoryStream = new ByteArrayOutputStream()
          try  {
            val fakeWriter = new LEDataOutputStream(writeMemoryStream)
            try {
              {
                // authKey: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.authKey)
                val after = writeMemoryStream.size()
                val length = after - before
                writer.writeInt(length)
                require(length >= 1, "Invalid UEBA field length: " + length)
                require(length <= 2147483647, "Invalid UEBA field length: " + length)
              }
            } finally {
              fakeWriter.close()
            }
            writeMemoryStream.flush()
            writer.write(writeMemoryStream.toByteArray)
          } finally {
              writeMemoryStream.close()
          }
        } else {
          writer.writeByte(header.toInt)
          BaboonBinTools.writeString(writer, value.authKey)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkRequest.Connect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            NetworkRequest.Connect(
              authKey = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // authKey: #str
        1
      }
    
      def baboonDomainVersion: String = NetworkRequest.Connect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Connect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Connect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Connect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Connect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Connect]] = Lazy(NetworkRequest.Connect_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Connect]] = cachedLazyInstance
      override def instance: BaboonBinCodec[NetworkRequest.Connect] = LazyInstance.value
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
      def codecUeba: BaboonBinCodec[NetworkRequest.Disconnect] = NetworkRequest.Disconnect_UEBACodec.instance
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
    
    
    object Disconnect_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[NetworkRequest.Disconnect, BaboonBinCodec[NetworkRequest.Disconnect]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkRequest.Disconnect): Unit = {
        if (this ne LazyInstance.value) {
          LazyInstance.value.encode(ctx, writer, value)
          return
        }
        
        var header: Byte = 0b0000000;
        
        if (ctx.useIndices) {
          header = (header | 0b0000001).toByte
          writer.writeByte(header.toInt)
          val writeMemoryStream = new ByteArrayOutputStream()
          try  {
            val fakeWriter = new LEDataOutputStream(writeMemoryStream)
            try {
              
            } finally {
              fakeWriter.close()
            }
            writeMemoryStream.flush()
            writer.write(writeMemoryStream.toByteArray)
          } finally {
              writeMemoryStream.close()
          }
        } else {
          writer.writeByte(header.toInt)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkRequest.Disconnect] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            NetworkRequest.Disconnect(
              
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        0
      }
    
      def baboonDomainVersion: String = NetworkRequest.Disconnect.baboonDomainVersion
      
      def baboonDomainIdentifier: String = NetworkRequest.Disconnect.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = NetworkRequest.Disconnect.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = NetworkRequest.Disconnect.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = NetworkRequest.Disconnect.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Disconnect]] = Lazy(NetworkRequest.Disconnect_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkRequest.Disconnect]] = cachedLazyInstance
      override def instance: BaboonBinCodec[NetworkRequest.Disconnect] = LazyInstance.value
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
    def codecUeba: BaboonBinCodec[NetworkRequest] = NetworkRequest_UEBACodec.instance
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
  
  
  object NetworkRequest_UEBACodec extends BaboonBinCodec.BaseGenerated[NetworkRequest, BaboonBinCodec[NetworkRequest]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: NetworkRequest): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case status: NetworkRequest.Status => writer.writeByte(0)
          NetworkRequest.Status_UEBACodec.instance.encode(ctx, writer, status)
        case connect: NetworkRequest.Connect => writer.writeByte(1)
          NetworkRequest.Connect_UEBACodec.instance.encode(ctx, writer, connect)
        case disconnect: NetworkRequest.Disconnect => writer.writeByte(2)
          NetworkRequest.Disconnect_UEBACodec.instance.encode(ctx, writer, disconnect)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, NetworkRequest] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => NetworkRequest.Status_UEBACodec.instance.decode(ctx, wire)
        case 1 => NetworkRequest.Connect_UEBACodec.instance.decode(ctx, wire)
        case 2 => NetworkRequest.Disconnect_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to NetworkRequest: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = NetworkRequest.baboonDomainVersion
    
    def baboonDomainIdentifier: String = NetworkRequest.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = NetworkRequest.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[NetworkRequest]] = Lazy(NetworkRequest_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[NetworkRequest]] = cachedLazyInstance
    override def instance: BaboonBinCodec[NetworkRequest] = LazyInstance.value
  }
}