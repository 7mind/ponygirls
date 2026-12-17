import io.circe.Decoder.{decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}


package reins.api {
  sealed trait Content extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Content.baboonDomainVersion
    override def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Content.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Content.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Content.baboonMinReaderVersions
  }
  
  object Content {
    final case class Question(
      options: List[String],
      recommended: List[Int],
      recommendation: String,
      answer: Option[String]
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Question.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Question.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Question.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Question.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Question.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Question.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Question.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Question.baboonAdtType
    }
    
    object Question {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#Question"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Question] = Content.Question_JsonCodec.instance
    }
    
    object Question_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Question, BaboonJsonCodec[Content.Question]] {
      def encode(ctx: BaboonCodecContext, value: Content.Question): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "options" -> Json.fromValues(value.options.map(e => Json.fromString(e))),
          "recommended" -> Json.fromValues(value.recommended.map(e => Json.fromInt(e))),
          "recommendation" -> Json.fromString(value.recommendation),
          "answer" -> value.answer.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Question] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              options <- getField(jsonObject, "options").flatMap(v => decodeList(decodeString)(v.hcursor))
              recommended <- getField(jsonObject, "recommended").flatMap(v => decodeList(BaboonJsonCodec.decodeInt)(v.hcursor))
              recommendation <- getField(jsonObject, "recommendation").flatMap(v => decodeString(v.hcursor))
              answer <- getField(jsonObject, "answer").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.Question(options,recommended,recommendation,answer)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Question: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Question.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Question.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Question.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Question.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Question.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Question]] = Lazy(Content.Question_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Question]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Question] = LazyInstance.value
    }
    
    
    final case class OperatorAction(
      instructions: String,
      note: Option[String]
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.OperatorAction.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.OperatorAction.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.OperatorAction.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.OperatorAction.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.OperatorAction.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.OperatorAction.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.OperatorAction.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.OperatorAction.baboonAdtType
    }
    
    object OperatorAction {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#OperatorAction"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.OperatorAction] = Content.OperatorAction_JsonCodec.instance
    }
    
    object OperatorAction_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.OperatorAction, BaboonJsonCodec[Content.OperatorAction]] {
      def encode(ctx: BaboonCodecContext, value: Content.OperatorAction): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "instructions" -> Json.fromString(value.instructions),
          "note" -> value.note.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.OperatorAction] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              instructions <- getField(jsonObject, "instructions").flatMap(v => decodeString(v.hcursor))
              note <- getField(jsonObject, "note").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.OperatorAction(instructions,note)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to OperatorAction: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.OperatorAction.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.OperatorAction.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.OperatorAction.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.OperatorAction.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.OperatorAction.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.OperatorAction]] = Lazy(Content.OperatorAction_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.OperatorAction]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.OperatorAction] = LazyInstance.value
    }
    
    
    final case class Answer(
      text: Option[String]
    ) extends Content with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Content.Answer.baboonDomainVersion
      override def baboonDomainIdentifier: String = Content.Answer.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Content.Answer.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Content.Answer.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Content.Answer.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Content.Answer.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Content.Answer.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Content.Answer.baboonAdtType
    }
    
    object Answer {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Content]#Answer"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Content"
      def baboonAdtType: _root_.java.lang.Class[?] = Content.getClass
      def codecJson: BaboonJsonCodec[Content.Answer] = Content.Answer_JsonCodec.instance
    }
    
    object Answer_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Content.Answer, BaboonJsonCodec[Content.Answer]] {
      def encode(ctx: BaboonCodecContext, value: Content.Answer): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "text" -> value.text.map(v => Json.fromString(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content.Answer] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              text <- getField(jsonObject, "text").flatMap(v => decodeOption(decodeString)(v.hcursor))
            } yield Content.Answer(text)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Answer: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Content.Answer.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Content.Answer.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Content.Answer.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Content.Answer.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Content.Answer.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content.Answer]] = Lazy(Content.Answer_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Content.Answer]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Content.Answer] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Content"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Content] = Content_JsonCodec.instance
  }
  
  object Content_JsonCodec extends BaboonJsonCodec.BaseGenerated[Content, BaboonJsonCodec[Content]] {
    def encode(ctx: BaboonCodecContext, value: Content): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case question: Content.Question => Json.obj("Question" -> Content.Question_JsonCodec.instance.encode(ctx, question))
        
        case operatoraction: Content.OperatorAction => Json.obj("OperatorAction" -> Content.OperatorAction_JsonCodec.instance.encode(ctx, operatoraction))
        
        case answer: Content.Answer => Json.obj("Answer" -> Content.Answer_JsonCodec.instance.encode(ctx, answer))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Content] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Question" =>
                  Content.Question_JsonCodec.instance.decode(ctx, json)
                
                case "OperatorAction" =>
                  Content.OperatorAction_JsonCodec.instance.decode(ctx, json)
                
                case "Answer" =>
                  Content.Answer_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Content: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Content.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Content.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Content.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Content]] = Lazy(Content_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Content]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Content] = LazyInstance.value
  }
}