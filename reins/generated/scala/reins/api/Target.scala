import io.circe.Decoder.decodeString
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}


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
}