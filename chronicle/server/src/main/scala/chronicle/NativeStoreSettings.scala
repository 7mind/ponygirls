package chronicle

import cats.syntax.all.*
import io.circe.{ACursor,Decoder,DecodingFailure,HCursor}
import java.nio.file.Path
import ponygirls.clickhouse.{ClickHouseWait,Endpoint}
import ponygirls.mongodb.{MongoEndpoint,MongoLimits,MongoLogin}
import ponygirls.runtime.DatabaseWait
import ponygirls.storage.{Files,Store}
import chronicle.storage.clickhouse.ClickHouseRelease
import chronicle.storage.files.RootBinding
import chronicle.storage.mongodb.MongoRelease
import chronicle.storage.transfer.Manifest.Bounds
import scala.concurrent.duration.FiniteDuration

/** Only the selected native endpoint, after decoding and without having opened a client or a file root. */
private[chronicle] enum NativeStoreSettings {
  case Mongo(endpoint: MongoEndpoint, startWait: FiniteDuration, placement: NativeStoreSettings.Placement)
  case ClickHouse(endpoint: Endpoint, startWait: FiniteDuration, placement: NativeStoreSettings.Placement)
}

private[chronicle] object NativeStoreSettings {
  enum Placement {
    case InStore
    case OnDisk(root: Path)
    /** A directory that a completed file-placed transfer handed off: its location, the complete pin the operator selected
      * independently of the database and of the directory, and the bounds the transfer ran under. No reader of this
      * revision makes one: a store's release leaf does, from a dedicated member of its own, for its own launcher. */
    case Inherited(location: Path, pin: RootBinding, bounds: Bounds)
  }

  private val mongoKey = "mongodb"
  private val clickHouseKey = "clickhouse"
  private val filesKey = "files"
  private val rootKey = "data_dir"
  private val urlKey = "url"
  private val databaseKey = "database"
  private val userKey = "user"
  private val passwordKey = "passwordFile"
  private val sourceKey = "authSource"
  private val waitKey = "startWaitMs"
  private val common = Set(urlKey,databaseKey,userKey,passwordKey,waitKey)
  private val mongoMembers = common + sourceKey
  private val mongoLogin = s"$mongoKey.$userKey, $mongoKey.$passwordKey and $mongoKey.$sourceKey must be supplied together"
  private val mongoEndpoint = s"invalid $mongoKey.$urlKey, $mongoKey.$databaseKey, $mongoKey.$userKey or $mongoKey.$sourceKey"
  private val clickHouseEndpoint = s"invalid $clickHouseKey.$urlKey, $clickHouseKey.$databaseKey or $clickHouseKey.$userKey"
  private[chronicle] def invalid(member: String): String = s"invalid $member"
  /** The one reason PostgreSQL and memory refuse a `files` that selects the file system: their file-system placement has no
    * entrance in this revision, so the uploads would silently stay in the store. Fixed text: no path, no `data_dir`. */
  private[chronicle] val filesystemNotSelectable = s"$filesKey: the file-system placement is not selectable on this store in this revision"
  // A method: a leaf's own named failures may be made with `invalid` of this object, which then initialises first.
  private[chronicle] def namedFailures: Set[String] =
    common.map(key => invalid(s"$clickHouseKey.$key")) ++ mongoMembers.map(key => invalid(s"$mongoKey.$key")) ++
      Set(invalid(mongoKey),invalid(clickHouseKey),invalid(filesKey),invalid(rootKey),mongoLogin,mongoEndpoint,clickHouseEndpoint,filesystemNotSelectable) ++
      MongoRelease.namedFailures ++ ClickHouseRelease.namedFailures

  def read(cursor: HCursor,choice: Store.AxisChoiceDef): Decoder.Result[Option[NativeStoreSettings]] = choice match {
    // Each store's leaf makes what it serves of its validated section, and only on its own selection.
    case Store.Mongo => mongo(cursor).flatMap(MongoRelease.settings(cursor,_)).map(Some(_))
    case Store.ClickHouse => clickHouse(cursor).flatMap(ClickHouseRelease.settings(cursor,_)).map(Some(_))
    // PostgreSQL and memory read the same member by the same rule; only the store's own placement is served there.
    case _ => selection(cursor).flatMap {
      case Files.InStore => Right(None)
      case _ => Left(DecodingFailure(filesystemNotSelectable,cursor.downField(filesKey).history))
    }
  }

  private def section(cursor: HCursor,key: String,members: Set[String]): Decoder.Result[HCursor] = {
    val down=cursor.downField(key)
    down.success.filter(_.keys.exists(_.forall(members))).toRight(DecodingFailure(invalid(key),down.history))
  }
  private[chronicle] def string(section: HCursor,prefix: String,key: String): Decoder.Result[String] =
    section.get[String](key).left.map(_ => DecodingFailure(invalid(s"$prefix.$key"),section.downField(key).history))
  private[chronicle] def optional(section: HCursor,prefix: String,key: String): Decoder.Result[Option[String]] =
    if(section.downField(key).focus.isEmpty) Right(None) else string(section,prefix,key).map(Some(_))
  private def bound(section: HCursor,prefix: String,default: FiniteDuration,checked: Long => Option[FiniteDuration]): Decoder.Result[FiniteDuration] = {
    val down=section.downField(waitKey)
    down.focus.fold[Decoder.Result[FiniteDuration]](Right(default))(_.asNumber.flatMap(_.toLong).flatMap(checked)
      .toRight(DecodingFailure(invalid(s"$prefix.$waitKey"),down.history)))
  }
  private def validated[A](where: ACursor,reason: String)(read: => A): Decoder.Result[A] =
    try Right(read) catch { case _: IllegalArgumentException | _: java.net.URISyntaxException => Left(DecodingFailure(reason,where.history)) }
  private[chronicle] def absolute(where: ACursor,member: String,value: String): Decoder.Result[Path] = validated(where,invalid(member)) {
    val path=Path.of(value)
    require(path.isAbsolute)
    path
  }
  /** `files`: absent is the store; a string `Files.choice` knows; anything else is `invalid files`. */
  private def selection(cursor: HCursor): Decoder.Result[Files.AxisChoiceDef] = {
    val files=cursor.downField(filesKey)
    files.focus.fold[Decoder.Result[Files.AxisChoiceDef]](Right(Files.InStore))(_.asString.flatMap(Files.choice)
      .toRight(DecodingFailure(invalid(filesKey),files.history)))
  }
  private def placement(cursor: HCursor): Decoder.Result[Placement] = {
    val files=cursor.downField(filesKey)
    selection(cursor).flatMap {
      case Files.InStore => Right(Placement.InStore)
      case Files.Filesystem =>
        val root=cursor.downField(rootKey)
        root.as[String].left.map(_ => DecodingFailure(invalid(rootKey),root.history))
          .flatMap(value => absolute(root,rootKey,value)).map(Placement.OnDisk(_))
      case _ => Left(DecodingFailure(invalid(filesKey),files.history))
    }
  }
  private def clickHouse(cursor: HCursor): Decoder.Result[ClickHouse] = for {
    sub <- section(cursor,clickHouseKey,common)
    url <- string(sub,clickHouseKey,urlKey)
    uri <- validated(sub.downField(urlKey),invalid(s"$clickHouseKey.$urlKey")) {
      val parsed=new java.net.URI(url)
      require(parsed.getPort!=0 && parsed.getPort<=65535)
      parsed
    }
    database <- string(sub,clickHouseKey,databaseKey)
    user <- string(sub,clickHouseKey,userKey)
    file <- optional(sub,clickHouseKey,passwordKey)
    path <- file.traverse(value => absolute(sub.downField(passwordKey),s"$clickHouseKey.$passwordKey",value))
    endpoint <- validated(sub,clickHouseEndpoint) {
      val selected=Endpoint(uri,database,user,path)
      selected.validate()
      selected
    }
    waitFor <- bound(sub,clickHouseKey,ClickHouseWait.defaultBound,ClickHouseWait.startWait)
    bytes <- placement(cursor)
  } yield ClickHouse(endpoint,waitFor,bytes)

  private def mongo(cursor: HCursor): Decoder.Result[Mongo] = for {
    sub <- section(cursor,mongoKey,mongoMembers)
    url <- string(sub,mongoKey,urlKey)
    database <- string(sub,mongoKey,databaseKey)
    user <- optional(sub,mongoKey,userKey)
    file <- optional(sub,mongoKey,passwordKey)
    source <- optional(sub,mongoKey,sourceKey)
    login <- (user,file,source) match {
      case (None,None,None) => Right(None)
      case (Some(who),Some(value),Some(auth)) => absolute(sub.downField(passwordKey),s"$mongoKey.$passwordKey",value).map(path => Some(MongoLogin(who,path,auth)))
      case _ => Left(DecodingFailure(mongoLogin,sub.history))
    }
    endpoint <- validated(sub,mongoEndpoint) {
      val selected=MongoEndpoint(url,database,login)
      selected.validate()
      val options=new com.mongodb.ConnectionString(selected.uri)
      require(Option(options.getMinConnectionPoolSize).forall(_.intValue()<=MongoLimits.production.readers.maxActive+2))
      selected
    }
    waitFor <- bound(sub,mongoKey,DatabaseWait.defaultBound,DatabaseWait.startWait)
    bytes <- placement(cursor)
  } yield Mongo(endpoint,waitFor,bytes)
}
