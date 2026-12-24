import io.circe.Decoder.{decodeBoolean, decodeList, decodeOption, decodeString}
import io.circe.Json
import _root_.baboon.runtime.shared.{BaboonJsonCodec, BaboonAdtMemberMeta, BaboonCodecContext, BaboonGeneratedLatest, Lazy}


package reins.api {
  sealed trait Result extends BaboonGeneratedLatest {
    override def baboonDomainVersion: String = Result.baboonDomainVersion
    override def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    override def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
    override def baboonSameInVersions: List[String] = Result.baboonSameInVersions
    override def baboonForwardReadable: Map[String, String] = Result.baboonForwardReadable
    override def baboonMinReaderVersions: Map[String, String] = Result.baboonMinReaderVersions
  }
  
  object Result {
    final case class Page(
      items: List[Summary],
      nextOffset: Option[Int]
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Page.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Page.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Page.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Page.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Page.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Page.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Page.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Page.baboonAdtType
    }
    
    object Page {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Page"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Page] = Result.Page_JsonCodec.instance
    }
    
    object Page_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Page, BaboonJsonCodec[Result.Page]] {
      def encode(ctx: BaboonCodecContext, value: Result.Page): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "items" -> Json.fromValues(value.items.map(e => Summary_JsonCodec.instance.encode(ctx, e))),
          "nextOffset" -> value.nextOffset.map(v => Json.fromInt(v)).getOrElse(Json.Null)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Page] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              items <- getField(jsonObject, "items").flatMap(v => decodeList(Summary_JsonCodec.circeDecoder)(v.hcursor))
              nextOffset <- getField(jsonObject, "nextOffset").flatMap(v => decodeOption(BaboonJsonCodec.decodeInt)(v.hcursor))
            } yield Result.Page(items,nextOffset)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Page: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Page.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Page.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Page.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Page.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Page.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Page]] = Lazy(Result.Page_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Page]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Page] = LazyInstance.value
    }
    
    
    final case class Detail(
      item: Item
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Detail.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Detail.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Detail.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Detail.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Detail.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Detail.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Detail.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Detail.baboonAdtType
    }
    
    object Detail {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Detail"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Detail] = Result.Detail_JsonCodec.instance
    }
    
    object Detail_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Detail, BaboonJsonCodec[Result.Detail]] {
      def encode(ctx: BaboonCodecContext, value: Result.Detail): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "item" -> Item_JsonCodec.instance.encode(ctx, value.item)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Detail] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              item <- getField(jsonObject, "item").flatMap(v => Item_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Detail(item)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Detail: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Detail.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Detail.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Detail.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Detail.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Detail.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Detail]] = Lazy(Result.Detail_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Detail]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Detail] = LazyInstance.value
    }
    
    
    final case class Saved(
      id: String,
      revision: Int
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Saved.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Saved.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Saved.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Saved.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Saved.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Saved.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Saved.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Saved.baboonAdtType
    }
    
    object Saved {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Saved"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Saved] = Result.Saved_JsonCodec.instance
    }
    
    object Saved_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Saved, BaboonJsonCodec[Result.Saved]] {
      def encode(ctx: BaboonCodecContext, value: Result.Saved): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "id" -> Json.fromString(value.id),
          "revision" -> Json.fromInt(value.revision)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Saved] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              id <- getField(jsonObject, "id").flatMap(v => decodeString(v.hcursor))
              revision <- getField(jsonObject, "revision").flatMap(v => BaboonJsonCodec.decodeInt(v.hcursor))
            } yield Result.Saved(id,revision)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Saved: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Saved.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Saved.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Saved.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Saved.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Saved.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Saved]] = Lazy(Result.Saved_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Saved]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Saved] = LazyInstance.value
    }
    
    
    final case class Submitted(
      busy: Boolean
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Submitted.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Submitted.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Submitted.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Submitted.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Submitted.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Submitted.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Submitted.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Submitted.baboonAdtType
    }
    
    object Submitted {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Submitted"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Submitted] = Result.Submitted_JsonCodec.instance
    }
    
    object Submitted_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Submitted, BaboonJsonCodec[Result.Submitted]] {
      def encode(ctx: BaboonCodecContext, value: Result.Submitted): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "busy" -> Json.fromBoolean(value.busy)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Submitted] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              busy <- getField(jsonObject, "busy").flatMap(v => decodeBoolean(v.hcursor))
            } yield Result.Submitted(busy)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Submitted: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Submitted.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Submitted.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Submitted.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Submitted.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Submitted.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Submitted]] = Lazy(Result.Submitted_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Submitted]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Submitted] = LazyInstance.value
    }
    
    
    final case class Renamed(
      name: String
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Renamed.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Renamed.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Renamed.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Renamed.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Renamed.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Renamed.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Renamed.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Renamed.baboonAdtType
    }
    
    object Renamed {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Renamed"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Renamed] = Result.Renamed_JsonCodec.instance
    }
    
    object Renamed_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Renamed, BaboonJsonCodec[Result.Renamed]] {
      def encode(ctx: BaboonCodecContext, value: Result.Renamed): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "name" -> Json.fromString(value.name)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Renamed] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              name <- getField(jsonObject, "name").flatMap(v => decodeString(v.hcursor))
            } yield Result.Renamed(name)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Renamed: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Renamed.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Renamed.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Renamed.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Renamed.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Renamed.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Renamed]] = Lazy(Result.Renamed_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Renamed]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Renamed] = LazyInstance.value
    }
    
    
    final case class Refused(
      code: Failure
    ) extends Result with BaboonAdtMemberMeta with BaboonGeneratedLatest {
      override def baboonDomainVersion: String = Result.Refused.baboonDomainVersion
      override def baboonDomainIdentifier: String = Result.Refused.baboonDomainIdentifier
      override def baboonTypeIdentifier: String = Result.Refused.baboonTypeIdentifier
      override def baboonSameInVersions: List[String] = Result.Refused.baboonSameInVersions
      override def baboonForwardReadable: Map[String, String] = Result.Refused.baboonForwardReadable
      override def baboonMinReaderVersions: Map[String, String] = Result.Refused.baboonMinReaderVersions
      override def baboonAdtTypeIdentifier: String = Result.Refused.baboonAdtTypeIdentifier
      override def baboonAdtType: _root_.java.lang.Class[?] = Result.Refused.baboonAdtType
    }
    
    object Refused {
      def baboonDomainVersion: String = "0.1.0"
      def baboonDomainIdentifier: String = "reins.api"
      def baboonTypeIdentifier: String = "reins.api/[reins.api/:#Result]#Refused"
      private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
      def baboonSameInVersions: List[String] = _baboonSameInVersions
      private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
      def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
      private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
      def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
      def baboonAdtTypeIdentifier: String = "reins.api/:#Result"
      def baboonAdtType: _root_.java.lang.Class[?] = Result.getClass
      def codecJson: BaboonJsonCodec[Result.Refused] = Result.Refused_JsonCodec.instance
    }
    
    object Refused_JsonCodec extends BaboonJsonCodec.BaseGeneratedAdt[Result.Refused, BaboonJsonCodec[Result.Refused]] {
      def encode(ctx: BaboonCodecContext, value: Result.Refused): Json = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.encode(ctx, value)
        }
        
        Json.obj(
          "code" -> Failure_JsonCodec.instance.encode(ctx, value.code)
        )
      }
      
      def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result.Refused] = {
        if (this ne LazyInstance.value) {
          return LazyInstance.value.decode(ctx, wire)
        }
        
        wire.asObject match {
          case Some(jsonObject) => for {
              code <- getField(jsonObject, "code").flatMap(v => Failure_JsonCodec.circeDecoder(v.hcursor))
            } yield Result.Refused(code)
          case _ => Left(new IllegalArgumentException("Cannot decode $wire to Refused: object expected"))
        }
      }
    
      def baboonDomainVersion: String = Result.Refused.baboonDomainVersion
      
      def baboonDomainIdentifier: String = Result.Refused.baboonDomainIdentifier
      
      def baboonTypeIdentifier: String = Result.Refused.baboonTypeIdentifier
      
      def baboonAdtTypeIdentifier: String = Result.Refused.baboonAdtTypeIdentifier
      
      def baboonAdtType: _root_.java.lang.Class[?] = Result.Refused.baboonAdtType
    
      private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result.Refused]] = Lazy(Result.Refused_JsonCodec)
      override protected def LazyInstance: Lazy[BaboonJsonCodec[Result.Refused]] = cachedLazyInstance
      override def instance: BaboonJsonCodec[Result.Refused] = LazyInstance.value
    }
    def baboonDomainVersion: String = "0.1.0"
    def baboonDomainIdentifier: String = "reins.api"
    def baboonTypeIdentifier: String = "reins.api/:#Result"
    private lazy val _baboonSameInVersions: List[String] = List("0.1.0")
    def baboonSameInVersions: List[String] = _baboonSameInVersions
    private lazy val _baboonForwardReadable: Map[String, String] = Map("0.1.0" -> "identical")
    def baboonForwardReadable: Map[String, String] = _baboonForwardReadable
    private lazy val _baboonMinReaderVersions: Map[String, String] = Map("json-additive" -> "0.1.0", "prefix-compact" -> "0.1.0", "prefix-any-mode" -> "0.1.0", "identical" -> "0.1.0")
    def baboonMinReaderVersions: Map[String, String] = _baboonMinReaderVersions
    def codecJson: BaboonJsonCodec[Result] = Result_JsonCodec.instance
  }
  
  object Result_JsonCodec extends BaboonJsonCodec.BaseGenerated[Result, BaboonJsonCodec[Result]] {
    def encode(ctx: BaboonCodecContext, value: Result): Json = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.encode(ctx, value)
      }
      
      value match {
        case page: Result.Page => Json.obj("Page" -> Result.Page_JsonCodec.instance.encode(ctx, page))
        
        case detail: Result.Detail => Json.obj("Detail" -> Result.Detail_JsonCodec.instance.encode(ctx, detail))
        
        case saved: Result.Saved => Json.obj("Saved" -> Result.Saved_JsonCodec.instance.encode(ctx, saved))
        
        case submitted: Result.Submitted => Json.obj("Submitted" -> Result.Submitted_JsonCodec.instance.encode(ctx, submitted))
        
        case renamed: Result.Renamed => Json.obj("Renamed" -> Result.Renamed_JsonCodec.instance.encode(ctx, renamed))
        
        case refused: Result.Refused => Json.obj("Refused" -> Result.Refused_JsonCodec.instance.encode(ctx, refused))
      
        case _ => throw new IllegalArgumentException(s"Cannot encode $value: unexpected subclass")
      }
    }
    
    def decode(ctx: BaboonCodecContext, wire: Json): Either[Throwable, Result] = {
      if (this ne LazyInstance.value) {
        return LazyInstance.value.decode(ctx, wire)
      }
      
      wire.asObject match {
        case Some(jsonObject) =>
          jsonObject.toList.headOption match {
            case Some((key, json)) =>
              key match {
                case "Page" =>
                  Result.Page_JsonCodec.instance.decode(ctx, json)
                
                case "Detail" =>
                  Result.Detail_JsonCodec.instance.decode(ctx, json)
                
                case "Saved" =>
                  Result.Saved_JsonCodec.instance.decode(ctx, json)
                
                case "Submitted" =>
                  Result.Submitted_JsonCodec.instance.decode(ctx, json)
                
                case "Renamed" =>
                  Result.Renamed_JsonCodec.instance.decode(ctx, json)
                
                case "Refused" =>
                  Result.Refused_JsonCodec.instance.decode(ctx, json)
      
                case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: no matching value"))
              }
            case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: empty json object"))
          }
        case _ => Left(new IllegalArgumentException(s"Cannot decode $wire to Result: object expected"))
      }
    }
  
    def baboonDomainVersion: String = Result.baboonDomainVersion
    
    def baboonDomainIdentifier: String = Result.baboonDomainIdentifier
    
    def baboonTypeIdentifier: String = Result.baboonTypeIdentifier
  
    private lazy val cachedLazyInstance: Lazy[BaboonJsonCodec[Result]] = Lazy(Result_JsonCodec)
    override protected def LazyInstance: Lazy[BaboonJsonCodec[Result]] = cachedLazyInstance
    override def instance: BaboonJsonCodec[Result] = LazyInstance.value
  }
}