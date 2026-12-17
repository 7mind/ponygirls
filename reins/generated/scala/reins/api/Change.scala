import io.circe.Decoder.{decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}


package reins.api {
  sealed trait Change extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Change.baboonDomainVersion
    override def baboonDomainIdentifier: String = Change.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Change.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Change.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Change.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Change.baboonMinReaderVersions
  }
  
  object Change {
    final case class Answer(
      text: String
    ) extends Change with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Change.Answer.baboonDomainVersion
      override def baboonDomainIdentifier: String = Change.Answer.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Change.Answer.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Change.Answer.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Change.Answer.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Change.Answer.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Change.Answer.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Change.Answer.baboonAdtType
    }
    
    object Answer {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Change]#Answer"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Change"
      def baboonAdtType: _root_.java.lang.Class[?] = Change.getClass
      def codecJson: BaboonJsonCodec[Change.Answer] = Change.Answer_JsonCodec.instance
    }
    
    object Answer_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Change.Answer, BaboonJsonCodec[Change.Answer]] {
      def encode(ctx: BaboonCodecContext, value: Change.Answer): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change.Answer] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            } yield Change.Answer(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Answer: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Change.Answer.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Change.Answer.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Change.Answer.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Change.Answer.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Change.Answer.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change.Answer]] = Lazy(Change.Answer_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Change.Answer]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Change.Answer] = LazyInstance.value
    }
    
    
    final case class Done(
      note: Option[String]
    ) extends Change with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Change.Done.baboonDomainVersion
      override def baboonDomainIdentifier: String = Change.Done.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Change.Done.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Change.Done.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Change.Done.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Change.Done.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Change.Done.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Change.Done.baboonAdtType
    }
    
    object Done {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Change]#Done"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Change"
      def baboonAdtType: _root_.java.lang.Class[?] = Change.getClass
      def codecJson: BaboonJsonCodec[Change.Done] = Change.Done_JsonCodec.instance
    }
    
    object Done_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Change.Done, BaboonJsonCodec[Change.Done]] {
      def encode(ctx: BaboonCodecContext, value: Change.Done): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "note" -> value.note.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change.Done] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              note <- getField(jsonObject, "note").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Change.Done(note)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Done: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Change.Done.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Change.Done.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Change.Done.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Change.Done.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Change.Done.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change.Done]] = Lazy(Change.Done_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Change.Done]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Change.Done] = LazyInstance.value
    }
    
    
    final case class Dismiss(
      note: Option[String]
    ) extends Change with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Change.Dismiss.baboonDomainVersion
      override def baboonDomainIdentifier: String = Change.Dismiss.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Change.Dismiss.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Change.Dismiss.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Change.Dismiss.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Change.Dismiss.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Change.Dismiss.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Change.Dismiss.baboonAdtType
    }
    
    object Dismiss {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Change]#Dismiss"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Change"
      def baboonAdtType: _root_.java.lang.Class[?] = Change.getClass
      def codecJson: BaboonJsonCodec[Change.Dismiss] = Change.Dismiss_JsonCodec.instance
    }
    
    object Dismiss_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Change.Dismiss, BaboonJsonCodec[Change.Dismiss]] {
      def encode(ctx: BaboonCodecContext, value: Change.Dismiss): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "note" -> value.note.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change.Dismiss] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              note <- getField(jsonObject, "note").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Change.Dismiss(note)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Dismiss: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Change.Dismiss.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Change.Dismiss.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Change.Dismiss.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Change.Dismiss.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Change.Dismiss.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change.Dismiss]] = Lazy(Change.Dismiss_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Change.Dismiss]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Change.Dismiss] = LazyInstance.value
    }
    
    
    final case class FollowUp(
      text: String
    ) extends Change with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Change.FollowUp.baboonDomainVersion
      override def baboonDomainIdentifier: String = Change.FollowUp.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Change.FollowUp.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Change.FollowUp.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Change.FollowUp.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Change.FollowUp.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Change.FollowUp.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Change.FollowUp.baboonAdtType
    }
    
    object FollowUp {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Change]#FollowUp"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Change"
      def baboonAdtType: _root_.java.lang.Class[?] = Change.getClass
      def codecJson: BaboonJsonCodec[Change.FollowUp] = Change.FollowUp_JsonCodec.instance
    }
    
    object FollowUp_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Change.FollowUp, BaboonJsonCodec[Change.FollowUp]] {
      def encode(ctx: BaboonCodecContext, value: Change.FollowUp): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> Json.fromString(value.text)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change.FollowUp] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeString(v.hcursor))
            } yield Change.FollowUp(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to FollowUp: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Change.FollowUp.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Change.FollowUp.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Change.FollowUp.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Change.FollowUp.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Change.FollowUp.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change.FollowUp]] = Lazy(Change.FollowUp_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Change.FollowUp]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Change.FollowUp] = LazyInstance.value
    }
    
    
    final case class Viewed(
      
    ) extends Change with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Change.Viewed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Change.Viewed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Change.Viewed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Change.Viewed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Change.Viewed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Change.Viewed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Change.Viewed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Change.Viewed.baboonAdtType
    }
    
    object Viewed {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Change]#Viewed"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Change"
      def baboonAdtType: _root_.java.lang.Class[?] = Change.getClass
      def codecJson: BaboonJsonCodec[Change.Viewed] = Change.Viewed_JsonCodec.instance
    }
    
    object Viewed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Change.Viewed, BaboonJsonCodec[Change.Viewed]] {
      def encode(ctx: BaboonCodecContext, value: Change.Viewed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change.Viewed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(_) => Right(Change.Viewed())
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Viewed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Change.Viewed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Change.Viewed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Change.Viewed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Change.Viewed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Change.Viewed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change.Viewed]] = Lazy(Change.Viewed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Change.Viewed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Change.Viewed] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Change"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Change] = Change_JsonCodec.instance
  }
  
  object Change_JsonCodec extends BaboonJsonCodec.BaseGenerated[Change, BaboonJsonCodec[Change]] {
    def encode(ctx: BaboonCodecContext, value: Change): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case answer: Change.Answer => Json.obj("Answer" -> Change.Answer_JsonCodec.instance.encode(ctx, answer))
        
        case done: Change.Done => Json.obj("Done" -> Change.Done_JsonCodec.instance.encode(ctx, done))
        
        case dismiss: Change.Dismiss => Json.obj("Dismiss" -> Change.Dismiss_JsonCodec.instance.encode(ctx, dismiss))
        
        case followup: Change.FollowUp => Json.obj("FollowUp" -> Change.FollowUp_JsonCodec.instance.encode(ctx, followup))
        
        case viewed: Change.Viewed => Json.obj("Viewed" -> Change.Viewed_JsonCodec.instance.encode(ctx, viewed))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Change] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Answer" =>
                  Change.Answer_JsonCodec.instance.decode(ctx, json)
                
                case "Done" =>
                  Change.Done_JsonCodec.instance.decode(ctx, json)
                
                case "Dismiss" =>
                  Change.Dismiss_JsonCodec.instance.decode(ctx, json)
                
                case "FollowUp" =>
                  Change.FollowUp_JsonCodec.instance.decode(ctx, json)
                
                case "Viewed" =>
                  Change.Viewed_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Change: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Change: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Change: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Change.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Change.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Change.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Change]] = Lazy(Change_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Change]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Change] = LazyInstance.value
  }
}