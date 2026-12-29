package chronicle

import cats.effect.IO
import chronicle.storage.files.RootBinding
import chronicle.storage.transfer.FreezeId
import chronicle.storage.transfer.LostTargetCancellation.Confirmation
import io.circe.{HCursor, Json, JsonObject, Decoder}
import java.net.URI
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.clickhouse.{ClickHouseWait, Endpoint}
import ponygirls.mongodb.{MongoEndpoint, MongoLimits, MongoLogin}
import ponygirls.runtime.DatabaseWait
import scala.concurrent.duration.FiniteDuration
import scala.util.control.NonFatal

/** Command-only grammar. The serving configuration decoder never sees a native selector. */
private[chronicle] object TransferCommandConfig {
  enum Mode { case Run, Resume, Cancel }
  /** `lost` is the confirmation of `cancel UUID --target-is-lost H`; it exists only with `Mode.Cancel`. */
  final class Invocation private[TransferCommandConfig] (val config: Path, val mode: Mode, val id: FreezeId, val lost: Option[Confirmation])
  final case class Invalid(member: String) extends RuntimeException(s"invalid transfer member: $member")
  enum Target {
    case Mongo(endpoint: MongoEndpoint, waitFor: FiniteDuration)
    case ClickHouse(endpoint: Endpoint, waitFor: FiniteDuration)
  }
  /** One endpoint's declared Files placement: a candidate directory and that endpoint's own complete pin. Neither is
    * authority until `TransferCommandBindings.select` and the opened directory have checked them. */
  final case class Declared(directory: Path, pin: RootBinding)
  /** `Store` is the grammar without the two placement members; `Files` has both, each endpoint's own. */
  enum Placements {
    case Store
    case Files(source: Declared, target: Declared)
  }
  final class Spec private[TransferCommandConfig] (val invocation: Invocation, val source: ConfigFile,
    val sourceArchive: UUID, val scratch: Path, val target: Target, val placements: Placements)

  private def invalid(member: String): Nothing = throw Invalid(member)
  private def at[A](member: String)(read: => A): A = try read catch {
    case e: Invalid => throw e
    case NonFatal(_) => invalid(member)
  }
  private def require(ok: Boolean, member: String): Unit = if (!ok) invalid(member)
  private def uuid(value: String, member: String): UUID = at(member) {
    val parsed = UUID.fromString(value)
    require(parsed.toString == value && parsed != new UUID(0L, 0L), member)
    parsed
  }

  /** The flag that turns `cancel` into the declaration that the reserved target is lost. */
  val LostFlag = "--target-is-lost"

  /** `run|resume|cancel UUID`, or `cancel UUID --target-is-lost H` with H exactly 64 lowercase hexadecimal digits. Any
    * other shape (a missing, repeated or misplaced flag, an extra token, the flag with `run` or `resume`) is
    * `arguments`; a flag in its place with a malformed H is `confirmation`. */
  def arguments(args: List[String]): Invocation = args match {
    case List("migrate-store", config, action, id) =>
      val mode = action match {
        case "run" => Mode.Run
        case "resume" => Mode.Resume
        case "cancel" => Mode.Cancel
        case _ => invalid("mode")
      }
      val freeze = FreezeId(uuid(id, "freeze-id"))
      require(config.nonEmpty && !config.startsWith("-"), "CONFIG.json")
      new Invocation(at("CONFIG.json")(Path.of(config)), mode, freeze, None)
    case List("migrate-store", config, "cancel", id, LostFlag, confirmation) =>
      val freeze = FreezeId(uuid(id, "freeze-id"))
      require(config.nonEmpty && !config.startsWith("-"), "CONFIG.json")
      val lost = Confirmation.parse(confirmation).getOrElse(invalid("confirmation"))
      new Invocation(at("CONFIG.json")(Path.of(config)), Mode.Cancel, freeze, Some(lost))
    case _ => invalid("arguments")
  }

  /** The configuration path and its directory are trusted operator input; concurrent replacement is outside the loader's defense. */
  def load(args: List[String]): IO[Spec] = IO.blocking {
    val invocation = arguments(args)
    val json = at("CONFIG.json") {
      require(Files.isRegularFile(invocation.config), "CONFIG.json")
      new io.circe.jawn.JawnParser(None, false).parse(Files.readString(invocation.config)).fold(_ => invalid("CONFIG.json"), identity)
    }
    parse(invocation, json)
  }

  private val SourceMembers = Set("listenHost", "listenPort", "allowedOrigin", "secureCookies", "allowInsecureHttp",
    "jdbcUrl", "databaseUser", "databasePasswordFile", "databaseLimits", "users", "staticTokens", "maxBodyBytes",
    "maxFiles", "maxFileBytes", "maxMessages", "sessionTtlSeconds", "annotation", "embedding", "indexing", "accounts",
    "maxRawReadBytes", "maxIndexingBudgetBytes", "maxSmallJobBudgetBytes", "maxRecordBytes", "search")
  private val Mongo = "mongodb"
  private val ClickHouse = "clickhouse"
  private val Targets = Set(Mongo, ClickHouse)
  private val CommandMembers = Targets ++ Set("storage", "transfer")
  private val EndpointMembers = Set("url", "database", "user", "passwordFile", "startWaitMs")
  private val Scratch = "transfer.scratchDirectory"
  private val Archive = "transfer.sourceArchive"
  private val SourceKey = "sourcePlacement"
  private val TargetKey = "targetPlacement"
  private val SourcePlacement = s"transfer.$SourceKey"
  private val TargetPlacement = s"transfer.$TargetKey"
  private val PinMembers = Set("version", "archive", "nonce", "device", "inode")

  private def objectOf(json: Json, member: String, allowed: Set[String]): JsonObject = {
    val obj = json.asObject.getOrElse(invalid(member))
    // Never echo an unrecognized key: it might contain an accidentally pasted secret.
    require(obj.keys.forall(allowed), member)
    obj
  }
  private def required[A: Decoder](c: HCursor, scope: String, key: String): A =
    c.get[A](key).fold(_ => invalid(s"$scope.$key"), identity)
  private def optional[A: Decoder](c: HCursor, scope: String, key: String): Option[A] =
    c.downField(key).focus.map(_ => required[A](c, scope, key))
  private def file(value: String, member: String): Path = at(member) {
    val p = Path.of(value)
    require(p.isAbsolute && p.normalize() == p && p != p.getRoot, member)
    p
  }
  private def waitFor(c: HCursor, section: String, default: FiniteDuration, bound: Long => Option[FiniteDuration]): FiniteDuration =
    optional[Long](c, section, "startWaitMs").fold(default)(ms => bound(ms).getOrElse(invalid(s"$section.startWaitMs")))

  /** `{"files":{"directory":ABSOLUTE,"pin":{"version","archive","nonce","device","inode"}}}`: exactly these members,
    * every one required. The pin is as complete as `RootBinding`; nothing is defaulted, derived from the other
    * endpoint, or read from the directory. An unknown member is refused by the member's own name, never echoed. */
  private def placement(json: Json, member: String): Declared = {
    val files = Json.fromJsonObject(objectOf(json, member, Set("files"))).hcursor
    val where = s"$member.files"
    val declared = Json.fromJsonObject(objectOf(required[Json](files, member, "files"), where, Set("directory", "pin"))).hcursor
    val directory = file(required[String](declared, where, "directory"), s"$where.directory")
    val pinned = s"$where.pin"
    val pin = Json.fromJsonObject(objectOf(required[Json](declared, where, "pin"), pinned, PinMembers)).hcursor
    def number(key: String): Long = {
      val n = required[Long](pin, pinned, key)
      require(n >= 0L, s"$pinned.$key")
      n
    }
    val version = required[Int](pin, pinned, "version")
    Declared(directory, at(pinned)(RootBinding(version, uuid(required[String](pin, pinned, "archive"), s"$pinned.archive"),
      uuid(required[String](pin, pinned, "nonce"), s"$pinned.nonce"), number("device"), number("inode"))))
  }

  /** The two endpoints' placements are given together or not at all: a missing mate is never defaulted. */
  private def placements(transfer: JsonObject): Placements = (transfer(SourceKey), transfer(TargetKey)) match {
    case (None, None) => Placements.Store
    case (Some(source), Some(target)) => Placements.Files(placement(source, SourcePlacement), placement(target, TargetPlacement))
    case (None, Some(_)) => invalid(SourcePlacement)
    case (Some(_), None) => invalid(TargetPlacement)
  }

  private def mongo(json: Json): Target = {
    val c = Json.fromJsonObject(objectOf(json, Mongo, EndpointMembers + "authSource")).hcursor
    val login = (optional[String](c, Mongo, "user"), optional[String](c, Mongo, "passwordFile"), optional[String](c, Mongo, "authSource")) match {
      case (None, None, None) => None
      case (Some(user), Some(password), Some(source)) => Some(MongoLogin(user, file(password, "mongodb.passwordFile"), source))
      case _ => invalid("mongodb.login")
    }
    val endpoint = MongoEndpoint(required[String](c, Mongo, "url"), required[String](c, Mongo, "database"), login)
    at(Mongo) {
      endpoint.validate()
      val options = new com.mongodb.ConnectionString(endpoint.uri)
      require(Option(options.getMinConnectionPoolSize).forall(_.intValue() <= MongoLimits.production.readers.maxActive + 2), "mongodb.url")
    }
    Target.Mongo(endpoint, waitFor(c, Mongo, DatabaseWait.defaultBound, DatabaseWait.startWait))
  }

  private def clickhouse(json: Json): Target = {
    val c = Json.fromJsonObject(objectOf(json, ClickHouse, EndpointMembers)).hcursor
    val url = at("clickhouse.url")(new URI(required[String](c, ClickHouse, "url")))
    require(url.getPort != 0 && url.getPort <= 65535, "clickhouse.url")
    val endpoint = Endpoint(url, required[String](c, ClickHouse, "database"), required[String](c, ClickHouse, "user"),
      optional[String](c, ClickHouse, "passwordFile").map(file(_, "clickhouse.passwordFile")))
    at(ClickHouse)(endpoint.validate())
    Target.ClickHouse(endpoint, waitFor(c, ClickHouse, ClickHouseWait.defaultBound, ClickHouseWait.startWait))
  }

  // Serving readers are deliberately tolerant of extra members. An offline command must not
  // turn a misspelled setting into a default. Only owned structural objects are enumerated.
  private def checkSourceMembers(root: JsonObject): Unit = {
    def section(parent: JsonObject, key: String, name: String, allowed: Set[String]): Option[JsonObject] =
      parent(key).map(objectOf(_, name, allowed))
    def array(key: String, allowed: Set[String]): Unit = root(key).foreach { json =>
      json.asArray.getOrElse(invalid(key)).foreach(objectOf(_, key, allowed))
    }
    val transport = Set("endpoint", "credentialFile", "timeoutSeconds", "maxResponseBytes")
    section(root, "embedding", "embedding", transport ++ EmbeddingBlock.identityKeys + EmbeddingBlock.reportedKey)
    section(root, "annotation", "annotation", transport ++ Set("model", "revision", "requestPolicy", "protocol", "transitionMargin", "servingModel", "servingRevision", "servingPolicy")).foreach { annotation =>
      section(annotation, "requestPolicy", "annotation.requestPolicy", Set("identity", "responseTokens", "body"))
    }
    section(root, "databaseLimits", "databaseLimits", Set("maxConnections", "maxQueued", "queueTimeoutMs", "connectTimeoutMs",
      "statementTimeoutMs", "lockTimeoutMs", "idleTransactionTimeoutMs", "socketTimeoutMs", "startWaitMs", "requestConnections", "backgroundConnections"))
    section(root, "indexing", "indexing", Set("annotationSessions", "embeddingSessions", "embeddingRequests", "embeddingBatchSize", "incrementalPublication",
      "metadataHorizonWindows", "publicationStatementTimeoutMs", "annotationContinuations", "claimOrder", "bulkLanes", "providerBackoff",
      "largeLanes", "defaultEnabled", "allowOptIn", "allowOptOut"))
    section(root, "search", "search", Set("index", "indexDeadlineMs", "indexScan"))
    section(root, "accounts", "accounts", Set("enabled", "keyFile", "signup", "enrollment", "issuer", "reservedUsernames")).foreach { accounts =>
      section(accounts, "signup", "accounts.signup", Set("enabled", "requireApproval", "maxUsers"))
      section(accounts, "enrollment", "accounts.enrollment", Set("enabled", "ttlSeconds"))
    }
    array("users", Set("id", "login", "passwordHashFile", "enabled", "admin"))
    array("staticTokens", Set("id", "userId", "name", "scopes", "tokenFile"))
  }

  def parse(invocation: Invocation, json: Json): Spec = {
    val root = objectOf(json, "CONFIG.json", SourceMembers ++ CommandMembers)
    checkSourceMembers(root)
    val present = Targets.filter(root.contains)
    val selected = root("storage") match {
      case None => present.toList match { case name :: Nil => name; case _ => invalid("storage") }
      case Some(value) => value.asString match {
        case Some("postgresql") if present.size == 1 => present.head
        case Some(name) if present(name) => name
        case _ => invalid("storage")
      }
    }
    // Like Haystack, a section present but not selected is still validated; it is never opened.
    val endpoints = present.iterator.map { name =>
      val section = root(name).getOrElse(invalid(name))
      name -> (if (name == Mongo) mongo(section) else clickhouse(section))
    }.toMap
    val transferObject = objectOf(root("transfer").getOrElse(invalid("transfer")), "transfer",
      Set("sourceArchive", "scratchDirectory", SourceKey, TargetKey))
    val transfer = Json.fromJsonObject(transferObject).hcursor
    val archive = uuid(required[String](transfer, "transfer", "sourceArchive"), Archive)
    val scratch = file(required[String](transfer, "transfer", "scratchDirectory"), Scratch)
    val source = at("postgresql configuration") {
      ConfigFile.parse(Json.fromJsonObject(CommandMembers.foldLeft(root)((obj, name) => obj.remove(name))))
    }
    new Spec(invocation, source, archive, scratch, endpoints(selected), placements(transferObject))
  }
}
