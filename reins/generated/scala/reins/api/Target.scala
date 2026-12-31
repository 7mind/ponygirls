import scala.util.Try
import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonBinCodec, BaboonAdtMemberMeta, BaboonBinCodecIndexed, BaboonBinTools, BaboonCodecContext, BaboonGeneratedLatest, LEDataInputStream, LEDataOutputStream, Lazy}
import java.io.ByteArrayOutputStream


package reins.api {
  sealed trait Target extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Target.baboonDomainVersion
    override def baboonDomainIdentifier: String = Target.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Target.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Target.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Target.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Target.baboonMinReaderVersions
  }
  
  object Target {
    final case class Project(
      projectKey: String
    ) extends Target with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Target.Project.baboonDomainVersion
      override def baboonDomainIdentifier: String = Target.Project.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Target.Project.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Target.Project.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Target.Project.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Target.Project.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Target.Project.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Target.Project.baboonAdtType
    }
    
    object Project {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Target]#Project"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Target"
      def baboonAdtType: _root_.java.lang.Class[?] = Target.getClass
      def codecJson: BaboonJsonCodec[Target.Project] = Target.Project_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Target.Project] = Target.Project_UEBACodec.instance
    }
    
    object Project_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Target.Project, BaboonJsonCodec[Target.Project]] {
      def encode(ctx: BaboonCodecContext, value: Target.Project): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "projectKey" -> Json.fromString(value.projectKey)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Target.Project] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              projectKey <- getField(jsonObject, "projectKey").flatMap(v => decodeString(v.hcursor))
            } yield Target.Project(projectKey)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Project: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Target.Project.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Target.Project.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Target.Project.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Target.Project.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Target.Project.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Target.Project]] = Lazy(Target.Project_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Target.Project]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Target.Project] = LazyInstance.value
    }
    
    
    object Project_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Target.Project, BaboonBinCodec[Target.Project]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Target.Project): Unit = {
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
                // projectKey: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.projectKey)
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
          BaboonBinTools.writeString(writer, value.projectKey)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Target.Project] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Target.Project(
              projectKey = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // projectKey: #str
        1
      }
    
      def baboonDomainVersion: String = Target.Project.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Target.Project.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Target.Project.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Target.Project.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Target.Project.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Target.Project]] = Lazy(Target.Project_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Target.Project]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Target.Project] = LazyInstance.value
    }
         
    
    final case class Session(
      route: String
    ) extends Target with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Target.Session.baboonDomainVersion
      override def baboonDomainIdentifier: String = Target.Session.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Target.Session.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Target.Session.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Target.Session.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Target.Session.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Target.Session.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Target.Session.baboonAdtType
    }
    
    object Session {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Target]#Session"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Target"
      def baboonAdtType: _root_.java.lang.Class[?] = Target.getClass
      def codecJson: BaboonJsonCodec[Target.Session] = Target.Session_JsonCodec.instance
      def codecUeba: BaboonBinCodec[Target.Session] = Target.Session_UEBACodec.instance
    }
    
    object Session_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Target.Session, BaboonJsonCodec[Target.Session]] {
      def encode(ctx: BaboonCodecContext, value: Target.Session): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "route" -> Json.fromString(value.route)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Target.Session] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              route <- getField(jsonObject, "route").flatMap(v => decodeString(v.hcursor))
            } yield Target.Session(route)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Session: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Target.Session.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Target.Session.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Target.Session.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Target.Session.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Target.Session.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Target.Session]] = Lazy(Target.Session_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Target.Session]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Target.Session] = LazyInstance.value
    }
    
    
    object Session_UEBACodec extends BaboonBinCodec.BaseGeneratedAdt[Target.Session, BaboonBinCodec[Target.Session]] with BaboonBinCodecIndexed {
      def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Target.Session): Unit = {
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
                // route: #str
                val before = writeMemoryStream.size()
                writer.writeInt(before)
                BaboonBinTools.writeString(fakeWriter, value.route)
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
          BaboonBinTools.writeString(writer, value.route)
        }
      }
      
      
      def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Target.Session] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        for {
          index  <- _root_.ponygirls.wire.Ueba.header(wire)
          _      <- Try(if (ctx.useIndices) require(index == indexElementsCount(ctx), "Unexpected UEBA index count: " + index) else ()).toEither
          result <- Try {
            Target.Session(
              route = _root_.ponygirls.wire.Ueba.string(wire)
            )
          }.toEither
        } yield result
      }
      
      def indexElementsCount(ctx: BaboonCodecContext): Short = {
        // route: #str
        1
      }
    
      def baboonDomainVersion: String = Target.Session.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Target.Session.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Target.Session.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Target.Session.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Target.Session.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Target.Session]] = Lazy(Target.Session_UEBACodec)
      override protected def LazyInstance: Lazy[BaboonBinCodec[Target.Session]] = cachedLazyInstance
      override def instance: BaboonBinCodec[Target.Session] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Target"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Target] = Target_JsonCodec.instance
    def codecUeba: BaboonBinCodec[Target] = Target_UEBACodec.instance
  }
  
  object Target_JsonCodec extends BaboonJsonCodec.BaseGenerated[Target, BaboonJsonCodec[Target]] {
    def encode(ctx: BaboonCodecContext, value: Target): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case project: Target.Project => Json.obj("Project" -> Target.Project_JsonCodec.instance.encode(ctx, project))
        
        case session: Target.Session => Json.obj("Session" -> Target.Session_JsonCodec.instance.encode(ctx, session))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Target] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Project" =>
                  Target.Project_JsonCodec.instance.decode(ctx, json)
                
                case "Session" =>
                  Target.Session_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Target: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Target: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Target: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Target.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Target.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Target.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Target]] = Lazy(Target_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Target]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Target] = LazyInstance.value
  }
  
  
  object Target_UEBACodec extends BaboonBinCodec.BaseGenerated[Target, BaboonBinCodec[Target]] with BaboonBinCodecIndexed {
    def encode(ctx: BaboonCodecContext, writer: LEDataOutputStream, value: Target): Unit = {
      if (this ne LazyInstance.value) {
        LazyInstance.value.encode(ctx, writer, value)
        return
      }
      
      value match {
        case project: Target.Project => writer.writeByte(0)
          Target.Project_UEBACodec.instance.encode(ctx, writer, project)
        case session: Target.Session => writer.writeByte(1)
          Target.Session_UEBACodec.instance.encode(ctx, writer, session)
      }
    }
    
    
    def decode(ctx: BaboonCodecContext, wire: LEDataInputStream): Either[Throwable, Target] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      val asByte = wire.readByte();
      
      asByte match {
        case 0 => Target.Project_UEBACodec.instance.decode(ctx, wire)
        case 1 => Target.Session_UEBACodec.instance.decode(ctx, wire)
      
        case _ => Left(new RuntimeException(s"Cannot decode {wire} to Target: no matching value"))
      }
    }
    
    def indexElementsCount(ctx: BaboonCodecContext): Short = {
      0
    }
  
    def baboonDomainVersion: String = Target.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Target.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Target.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonBinCodec[Target]] = Lazy(Target_UEBACodec)
    override protected def LazyInstance: Lazy[BaboonBinCodec[Target]] = cachedLazyInstance
    override def instance: BaboonBinCodec[Target] = LazyInstance.value
  }
}