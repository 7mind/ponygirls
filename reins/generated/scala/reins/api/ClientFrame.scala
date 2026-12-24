import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}


package reins.api {
  sealed trait ClientFrame extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = ClientFrame.baboonDomainVersion
    override def baboonDomainIdentifier: String = ClientFrame.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = ClientFrame.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = ClientFrame.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = ClientFrame.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = ClientFrame.baboonMinReaderVersions
  }
  
  object ClientFrame {
    final case class Publish(
      presence: Presence
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Publish.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Publish.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Publish.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Publish.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Publish.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Publish.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Publish.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Publish.baboonAdtType
    }
    
    object Publish {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Publish"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Publish] = ClientFrame.Publish_JsonCodec.instance
    }
    
    object Publish_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Publish, BaboonJsonCodec[ClientFrame.Publish]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Publish): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "presence" -> Presence_JsonCodec.instance.encode(ctx, value.presence)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Publish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              presence <- getField(jsonObject, "presence").flatMap(v => Presence_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Publish(presence)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Publish: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Publish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Publish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Publish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Publish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Publish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Publish]] = Lazy(ClientFrame.Publish_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Publish]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Publish] = LazyInstance.value
    }
    
    
    final case class Finish(
      ticket: String,
      result: Result
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Finish.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Finish.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Finish.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Finish.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Finish.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Finish.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Finish.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Finish.baboonAdtType
    }
    
    object Finish {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Finish"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Finish] = ClientFrame.Finish_JsonCodec.instance
    }
    
    object Finish_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Finish, BaboonJsonCodec[ClientFrame.Finish]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Finish): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "ticket" -> Json.fromString(value.ticket),
          "result" -> Result_JsonCodec.instance.encode(ctx, value.result)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Finish] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              ticket <- getField(jsonObject, "ticket").flatMap(v => decodeString(v.hcursor))
              result <- getField(jsonObject, "result").flatMap(v => Result_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Finish(ticket,result)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Finish: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Finish.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Finish.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Finish.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Finish.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Finish.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Finish]] = Lazy(ClientFrame.Finish_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Finish]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Finish] = LazyInstance.value
    }
    
    
    final case class Call(
      id: Int,
      target: Target,
      command: Command
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Call.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Call.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Call.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Call.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Call.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Call.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Call.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Call.baboonAdtType
    }
    
    object Call {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Call"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Call] = ClientFrame.Call_JsonCodec.instance
    }
    
    object Call_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Call, BaboonJsonCodec[ClientFrame.Call]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Call): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromInt(value.id),
          "target" -> Target_JsonCodec.instance.encode(ctx, value.target),
          "command" -> Command_JsonCodec.instance.encode(ctx, value.command)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Call] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
              target <- getField(jsonObject, "target").flatMap(v => Target_JsonCodec.circeDecoder(v.hcursor))
              command <- getField(jsonObject, "command").flatMap(v => Command_JsonCodec.circeDecoder(v.hcursor))
            } yield ClientFrame.Call(id,target,command)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Call: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Call.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Call.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Call.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Call.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Call.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Call]] = Lazy(ClientFrame.Call_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Call]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Call] = LazyInstance.value
    }
    
    
    final case class Transcript(
      reset: Boolean,
      entries: List[Entry]
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Transcript.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Transcript.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Transcript.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Transcript.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Transcript.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Transcript.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Transcript.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Transcript.baboonAdtType
    }
    
    object Transcript {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Transcript"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Transcript] = ClientFrame.Transcript_JsonCodec.instance
    }
    
    object Transcript_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Transcript, BaboonJsonCodec[ClientFrame.Transcript]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Transcript): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "reset" -> Json.fromBoolean(value.reset),
          "entries" -> Json.fromValues(value.entries.map(e => Entry_JsonCodec.instance.encode(ctx, e)))
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Transcript] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              reset <- getField(jsonObject, "reset").flatMap(v => decodeBoolean(v.hcursor))
              entries <- getField(jsonObject, "entries").flatMap(v => decodeList(Entry_JsonCodec.circeDecoder)(v.hcursor))
            } yield ClientFrame.Transcript(reset,entries)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Transcript: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Transcript.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Transcript.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Transcript.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Transcript.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Transcript.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Transcript]] = Lazy(ClientFrame.Transcript_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Transcript]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Transcript] = LazyInstance.value
    }
    
    
    final case class Watch(
      route: Option[String]
    ) extends ClientFrame with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = ClientFrame.Watch.baboonDomainVersion
      override def baboonDomainIdentifier: String = ClientFrame.Watch.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = ClientFrame.Watch.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = ClientFrame.Watch.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = ClientFrame.Watch.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = ClientFrame.Watch.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = ClientFrame.Watch.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Watch.baboonAdtType
    }
    
    object Watch {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#ClientFrame]#Watch"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#ClientFrame"
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.getClass
      def codecJson: BaboonJsonCodec[ClientFrame.Watch] = ClientFrame.Watch_JsonCodec.instance
    }
    
    object Watch_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[ClientFrame.Watch, BaboonJsonCodec[ClientFrame.Watch]] {
      def encode(ctx: BaboonCodecContext, value: ClientFrame.Watch): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "route" -> value.route.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame.Watch] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              route <- getField(jsonObject, "route").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield ClientFrame.Watch(route)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Watch: object expected"))
        }
      }
    
      def baboonDomainVersion: String = ClientFrame.Watch.baboonDomainVersion
      
      def baboonDomainIdentifier: String = ClientFrame.Watch.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = ClientFrame.Watch.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = ClientFrame.Watch.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = ClientFrame.Watch.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Watch]] = Lazy(ClientFrame.Watch_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame.Watch]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[ClientFrame.Watch] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#ClientFrame"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[ClientFrame] = ClientFrame_JsonCodec.instance
  }
  
  object ClientFrame_JsonCodec extends BaboonJsonCodec.BaseGenerated[ClientFrame, BaboonJsonCodec[ClientFrame]] {
    def encode(ctx: BaboonCodecContext, value: ClientFrame): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case publish: ClientFrame.Publish => Json.obj("Publish" -> ClientFrame.Publish_JsonCodec.instance.encode(ctx, publish))
        
        case finish: ClientFrame.Finish => Json.obj("Finish" -> ClientFrame.Finish_JsonCodec.instance.encode(ctx, finish))
        
        case call: ClientFrame.Call => Json.obj("Call" -> ClientFrame.Call_JsonCodec.instance.encode(ctx, call))
        
        case transcript: ClientFrame.Transcript => Json.obj("Transcript" -> ClientFrame.Transcript_JsonCodec.instance.encode(ctx, transcript))
        
        case watch: ClientFrame.Watch => Json.obj("Watch" -> ClientFrame.Watch_JsonCodec.instance.encode(ctx, watch))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, ClientFrame] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Publish" =>
                  ClientFrame.Publish_JsonCodec.instance.decode(ctx, json)
                
                case "Finish" =>
                  ClientFrame.Finish_JsonCodec.instance.decode(ctx, json)
                
                case "Call" =>
                  ClientFrame.Call_JsonCodec.instance.decode(ctx, json)
                
                case "Transcript" =>
                  ClientFrame.Transcript_JsonCodec.instance.decode(ctx, json)
                
                case "Watch" =>
                  ClientFrame.Watch_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to ClientFrame: object expected"))
      }
    }
  
    def baboonDomainVersion: String = ClientFrame.baboonDomainVersion
    
    def baboonDomainIdentifier: String = ClientFrame.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = ClientFrame.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[ClientFrame]] = Lazy(ClientFrame_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[ClientFrame]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[ClientFrame] = LazyInstance.value
  }
}