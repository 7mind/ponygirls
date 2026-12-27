package manure

import io.circe.{Json, HCursor}
import java.net.{InetAddress, URI}
import java.nio.file.Path
import ponygirls.auth.IndexingPolicy
import ponygirls.auth.boundary.{DeclaredIdentityConfig,IdentityConfig,ProviderConfig,RuleConfig,SignInConfig,SignInSettings}
import ponygirls.auth.sso.{SignInConfigFault,SignInConfigReason}
import ponygirls.clickhouse.Endpoint
import ponygirls.mongodb.{MongoEndpoint, MongoLogin}
import ponygirls.retrieval.{EmbeddingManifest, EmbeddingSpace, EmbeddingTransport, HttpEmbeddingService}
import ponygirls.runtime.{DatabaseWait, JdbcConfig, JdbcLimits, JdbcPoolSizing}
import ponygirls.storage.{Files as PayloadFiles,Store}
import scala.concurrent.duration.*

final case class ApiOrigin(value: String, scheme: String, host: String, port: Int):
  def insecure: Boolean = scheme == "http"
object ApiOrigin:
  def parse(value: String): ApiOrigin =
    try
      val uri = URI.create(value)
      Require(Set("http","https")(uri.getScheme) && uri.getHost != null && uri.getRawUserInfo == null &&
        uri.getRawQuery == null && uri.getRawFragment == null && Set("", "/")(Option(uri.getRawPath).getOrElse("")) &&
        !value.exists(c => c.isWhitespace || c.isControl) && uri.getPort >= -1 && uri.getPort <= 65535, "bad-envelope")
      val scheme = uri.getScheme
      val host = uri.getHost.stripPrefix("[").stripSuffix("]").toLowerCase(java.util.Locale.ROOT)
      val port = if uri.getPort < 0 then if scheme == "https" then 443 else 80 else uri.getPort
      ApiOrigin(value.stripSuffix("/"),scheme,host,port)
    catch case _: IllegalArgumentException => throw DomainError("bad-envelope")
  def loopback(host: String): Boolean = Set("localhost","127.0.0.1","::1")(host) || host.endsWith(".localhost")

final case class Network(cidr: String):
  private val parts = cidr.split("/",-1)
  Require(parts.length == 2 && parts(0).matches("[0-9a-fA-F:.]+"), "bad-envelope")
  private val address = com.comcast.ip4s.IpAddress.fromString(parts(0)).getOrElse(throw DomainError("bad-envelope")).toBytes
  private val prefix = try parts(1).toInt catch case _: NumberFormatException => throw DomainError("bad-envelope")
  Require(prefix >= 0 && prefix <= address.length*8, "bad-envelope")
  def contains(remote: String): Boolean =
    try
      val candidate = InetAddress.getByName(remote).getAddress
      candidate.length == address.length && address.indices.forall { i =>
        val bits = math.min(8,math.max(0,prefix-i*8))
        val mask = (0xff << (8-bits)) & 0xff
        (address(i) & mask) == (candidate(i) & mask)
      }
    catch case _: Exception => false

/** How the service knows what its embedding service serves. The `embedding` block of the configuration says which of
  * the two it is, and one never stands in for the other. */
enum EmbeddingIdentity:
  /** The configuration states the embedding space: nothing is asked of the service and no answer is checked. */
  case Declared(space: EmbeddingSpace)
  /** The service publishes its manifest at `manifestUrl` and stamps its answers
    * ([[ponygirls.retrieval.HttpEmbeddingService.reported]]). */
  case Reported(manifestUrl: String)
object EmbeddingIdentity:
  /** The key of a reported identity. */
  val ManifestKey = "manifestUrl"
  /** The keys of a declared identity: the members of the embedding space, which the block states all or none of. */
  val DeclaredKeys: Vector[String] = Vector("model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix","normalization")
  /** The code of a block that states both kinds of identity or neither, and what a failed command says of it: the
    * keys, never a value. */
  val Refused = "embedding-identity"
  val RefusedMessage: String = s"embedding: state either $ManifestKey (the service reports its identity) or " +
    s"${DeclaredKeys.init.mkString(", ")} and ${DeclaredKeys.last} (the configuration declares it), never both and never neither"

/** The `embedding` block: how the embedding operation is reached and bounded (`transport`), which kind of identity the
  * service has, the admission bounds of the client and the settings of the indexing worker. */
final case class EmbeddingSettings(transport: EmbeddingTransport,identity: EmbeddingIdentity,maxConcurrent: Int,maxQueued: Int,batchSize: Int,leaseSeconds: Int,pollInterval: FiniteDuration):
  /** What is checked where the configuration is read. A declared identity: the endpoint it makes with the transport,
    * and the bounds of a manifest ([[ponygirls.retrieval.EmbeddingManifest.validate]]), within which a declared space
    * is as a reported one. A reported identity: what its service refuses of a configuration
    * ([[ponygirls.retrieval.HttpEmbeddingService.check]]: the transport's bounds, a manifest URL that is no full HTTP
    * URL or of another origin than the operation's); what its manifest states is checked by the same rules when a
    * start has learned it. */
  def validate(): Unit =
    identity match
      case EmbeddingIdentity.Declared(space) =>
        transport.endpoint(space).validate()
        EmbeddingManifest(space,None).validate()
      case EmbeddingIdentity.Reported(manifestUrl) => HttpEmbeddingService.check(transport,manifestUrl)
    Require(maxConcurrent > 0 && maxQueued >= 0 && batchSize > 0 && batchSize <= transport.maxBatch && leaseSeconds >= 3 && leaseSeconds <= 3600 && pollInterval > Duration.Zero, "bad-envelope")

final case class AccountSignupConfig(enabled: Boolean, requireApproval: Boolean, maxUsers: Int)
final case class AccountEnrollmentConfig(enabled: Boolean, ttlSeconds: Long)
/** The `accounts` block (design §6.1–§6.3). `enabled` is the master switch; it is never derived from the
  * creation flags. The key file is only named here; service acquisition reads it (`Auth`). `sso` is the block of
  * provider sign-in as it was read, absent while that is off: what of it needs neither a file nor the providers is
  * judged where the configuration is read ([[SignInFaults.check]]), the rest by service acquisition.
  */
final case class AccountsConfig(enabled: Boolean, keyFile: Option[Path], signup: AccountSignupConfig,
  enrollment: AccountEnrollmentConfig, issuer: String, reservedUsernames: Vector[String], sso: Option[SignInConfig] = None):
  def validate(users: Vector[UserConfig]): Unit =
    import ponygirls.auth.ImperativePolicy.*
    Require(enabled || !signup.enabled && !enrollment.enabled, "bad-envelope")
    Require(!enabled || keyFile.exists(p => p.isAbsolute && !p.normalize().startsWith(AccountsConfig.store)), "bad-envelope")
    Require(!enabled || users.exists(u => u.enabled && u.admin), "bad-envelope")
    Require(signup.maxUsers >= 1 && signup.maxUsers <= HardUserCeiling &&
      enrollment.ttlSeconds >= MinimumEnrollmentTtl.getSeconds && enrollment.ttlSeconds <= MaximumEnrollmentTtl.getSeconds &&
      issuer.nonEmpty && issuer.length <= IssuerMaximumLength && !issuer.exists(c => c.isControl || c == ':') &&
      reservedUsernames.forall(validUsername), "bad-envelope")
object AccountsConfig:
  private val store = Path.of("/nix/store")
  private val defaultMaxUsers = 100
  private val defaultEnrollmentTtlSeconds = 86400L
  private val service = "Manure"
  def defaultIssuer(origin: ApiOrigin): String = service + " (" + origin.host + ")"
  val defaultSignup: AccountSignupConfig = AccountSignupConfig(false,true,defaultMaxUsers)
  val defaultEnrollment: AccountEnrollmentConfig = AccountEnrollmentConfig(false,defaultEnrollmentTtlSeconds)

/** A fault of the `sso` block or of a user's `identities`: `detail` names the member as this configuration spells it
  * and says why, in fixed words. It holds no value of the configuration. */
private[manure] final class SignInConfigurationFailure(val detail: String) extends RuntimeException(detail)

/** What the loader of provider sign-in refuses (`SignInSettings`), in Manure's words. The loader names a member as the
  * account library spells it; here it is named as Manure's configuration has it: the block is `accounts.sso`, with
  * `session_days` and `password_form`, and a user is an element of the list `users`, named by its place and never by
  * its id, which is a value of the configuration. What is inside a provider's `settings` is the kind's own and is
  * spelled as the kind spells it. */
private[manure] object SignInFaults:
  private val block = Map("sso.sessionDays" -> "accounts.sso.session_days","sso.passwordForm" -> "accounts.sso.password_form")
  /** What follows a user's id in a member of the loader. */
  private val ofUser = "(?:\\.identities(?:\\[[0-9]+\\](?:\\.(?:provider|scope|subject))?)?)?"
  private val kindOfProvider = "accounts\\.sso\\.providers\\[[0-9]+\\]\\.kind"
  private def member(library: String,users: Vector[UserConfig]): String =
    if library == "sso" || library.startsWith("sso.") then block.getOrElse(library,"accounts." + library)
    else users.zipWithIndex.collectFirst {
      case (user,index) if library.startsWith("users." + user.id) && library.drop(6 + user.id.length).matches(ofUser) =>
        s"users[$index]" + library.drop(6 + user.id.length)
    }.getOrElse("users")
  private def reason(member: String,reason: SignInConfigReason): String = reason match
    case SignInConfigReason.Required => "required"
    case SignInConfigReason.Forbidden => "not accepted here"
    case SignInConfigReason.Malformed => "malformed"
    case SignInConfigReason.OutOfRange => "out of range"
    case SignInConfigReason.Duplicate => "given twice"
    case SignInConfigReason.Unreadable => "cannot be read"
    case SignInConfigReason.NotAssertable => "the provider cannot assert it"
    // What is known is named for a kind alone: the kinds are the process's, every other list holds configured values.
    case SignInConfigReason.Unknown(known) => if member.matches(kindOfProvider) then "unknown; this server has " + known.mkString(", ") else "unknown"
  def failure(fault: SignInConfigFault,users: Vector[UserConfig]): SignInConfigurationFailure =
    val named = member(fault.member,users)
    new SignInConfigurationFailure(named + ": " + reason(named,fault.reason))
  /** What needs neither a file nor the providers (`SignInSettings.checked`): shapes, ranges, names, and the references
    * between the members of the block and the users' identities. */
  def check(sso: Option[SignInConfig],users: Vector[UserConfig]): Unit =
    SignInSettings.checked(sso,UserConfigs.identities(users)).left.foreach(fault => throw failure(fault,users))

/** The store selected by `storage`. PostgreSQL uses the existing `database` section; memory has no section. */
enum StoreConfig:
  case Postgresql
  case ClickHouse(endpoint: Endpoint, startWait: FiniteDuration)
  case Mongo(endpoint: MongoEndpoint, startWait: FiniteDuration)
  case Memory

  private[manure] def validate(): Unit =
    def waitBound(wait: FiniteDuration): Unit =
      Require(wait >= DatabaseWait.minimumBound && wait <= DatabaseWait.maximumBound, "bad-envelope")
    this match
      case ClickHouse(endpoint,wait) =>
        Require(endpoint.uri.getPort != 0 && endpoint.uri.getPort <= 65535, "bad-envelope")
        try endpoint.validate() catch case _: IllegalArgumentException => throw DomainError("bad-envelope")
        waitBound(wait)
      case Mongo(endpoint,wait) =>
        // Parsing an SRV URI in the driver would resolve DNS TXT records. Validate direct replica-set URIs offline.
        Require(endpoint.uri.startsWith("mongodb://") && endpoint.login.forall(_.passwordFile.isAbsolute), "bad-envelope")
        try endpoint.validate() catch case _: IllegalArgumentException => throw DomainError("bad-envelope")
        waitBound(wait)
      case Postgresql | Memory => ()

/** Fixed configuration diagnostics: only names of known members and adapters, never values from the input. */
private[manure] enum FilesConfigurationFailure(val detail: String) extends RuntimeException(detail):
  case DirectoryOnly(member: DirectorySetting) extends FilesConfigurationFailure(s"files: store does not accept ${member.key}")

private[manure] enum DirectorySetting(val key: String):
  case DataDir extends DirectorySetting("data_dir")
  case RootBinding extends DirectorySetting("root_binding")
  case RootAuthority extends DirectorySetting("root_authority")
  case MigrationReceipt extends DirectorySetting("migration_receipt_dir")
  case MigrationBytes extends DirectorySetting("migration_manifest_max_bytes")
  case MigrationEntries extends DirectorySetting("migration_manifest_max_entries")
  case NativeMode extends DirectorySetting("native_mode")
  case PosixLibrary extends DirectorySetting("posix_library")

final case class Config(
  listenAddress: String, port: Int, payloadDirectory: Option[Path], apiOrigin: ApiOrigin, contentMode: String,
  contentSuffix: String, loopbackDev: Boolean, allowInsecureHttp: Boolean,
  allowedApiOrigins: Vector[ApiOrigin], trustedProxies: Vector[Network], users: Vector[UserConfig],
  limits: Limits, database: JdbcConfig, databaseStartWait: FiniteDuration, databasePool: JdbcPoolSizing, nativeMode: String, posixLibrary: Option[String],
  dashboardDir: Option[Path], unlockShellDir: Option[Path], maxConnections: Int,
  requestTimeout: FiniteDuration, sweepInterval: FiniteDuration, rateMapMaxEntries: Int,
  rateLimitPerMinute: Int, unlockRatePerMinute: Int, loginRatePerMinutePerIp: Int, embedding: Option[EmbeddingSettings], migrationReceiptDir: Option[Path], migrationManifestMaxBytes: Int, migrationManifestMaxEntries: Int, rootAuthority: Option[KubernetesRootConfig], viewerDir: Option[Path], rootBinding: RootBindingMode,
  accounts: Option[AccountsConfig], indexingPolicy: IndexingPolicy, store: StoreConfig, files: PayloadFiles.AxisChoiceDef
):
  /** The root used by filesystem operations only. Store-backed deployments have no payload path. */
  def dataDir: Path = payloadDirectory.getOrElse(throw DomainError("payload-directory-required"))
  def origins: Vector[ApiOrigin] = apiOrigin +: allowedApiOrigins
  def validate(): Unit =
    if files == PayloadFiles.InStore then
      import DirectorySetting.*
      Vector(DataDir -> payloadDirectory.nonEmpty, RootBinding -> (rootBinding != RootBindingMode.Strict),
        RootAuthority -> rootAuthority.nonEmpty, MigrationReceipt -> migrationReceiptDir.nonEmpty,
        MigrationBytes -> (migrationManifestMaxBytes != Config.defaultMigrationBytes),
        MigrationEntries -> (migrationManifestMaxEntries != Config.defaultMigrationEntries),
        NativeMode -> (nativeMode != Config.defaultNativeMode), PosixLibrary -> posixLibrary.nonEmpty)
        .collectFirst { case (member,true) => member }.foreach(member => throw FilesConfigurationFailure.DirectoryOnly(member))
    Require(listenAddress.nonEmpty && port >= 0 && port <= 65535 &&
      (files == PayloadFiles.InStore || payloadDirectory.exists(_.isAbsolute)) &&
      Set("path","subdomain")(contentMode) && Set("linked","shared")(nativeMode) &&
      (nativeMode != "shared" || posixLibrary.exists(p => Path.of(p).isAbsolute)) &&
      maxConnections > 0 && requestTimeout > Duration.Zero && sweepInterval > Duration.Zero &&
      rateMapMaxEntries > 0 && rateLimitPerMinute > 0 && unlockRatePerMinute > 0 && loginRatePerMinutePerIp > 0, "bad-envelope")
    Require(apiOrigin.scheme == "https" || loopbackDev || allowInsecureHttp, "bad-envelope")
    Require(!loopbackDev || ApiOrigin.loopback(apiOrigin.host), "bad-envelope")
    Require(allowedApiOrigins.isEmpty || contentMode == "path" && !loopbackDev, "bad-envelope")
    Require(origins.map(_.host).distinct.size == origins.size && origins.forall(o => !o.insecure || loopbackDev || allowInsecureHttp), "bad-envelope")
    if contentMode == "subdomain" || contentSuffix.nonEmpty then
      Require(contentSuffix.length <= 253 && contentSuffix.matches("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)*"), "bad-envelope")
    Require(!loopbackDev || contentSuffix.isEmpty || ApiOrigin.loopback(contentSuffix), "bad-envelope")
    Require(contentMode != "path" || !apiOrigin.host.takeWhile(_ != '.').matches("[0-9a-f]{32}"), "bad-envelope")
    UserConfig.validate(users)
    accounts.foreach(_.validate(users))
    SignInFaults.check(accounts.flatMap(_.sso),users)
    Require(migrationManifestMaxBytes > 0 && migrationManifestMaxBytes <= 536870912 && migrationManifestMaxEntries > 0, "bad-envelope")
    Require(rootBinding == RootBindingMode.Strict || rootAuthority.isEmpty && migrationReceiptDir.isEmpty,"root-binding-policy")
    rootAuthority.foreach { settings =>
      val writable=Vector(dataDir.normalize()) ++ migrationReceiptDir.map(_.normalize())
      Require(Vector(settings.caFile,settings.tokenFile,settings.podUidFile).forall(path => !writable.exists(path.startsWith)),"config")
    }
    database.validate(); store.validate(); embedding.foreach(_.validate())
    store match
      case _: StoreConfig.ClickHouse => limits.within(UnitBound.Engine)
      case _: StoreConfig.Mongo =>
        Require(limits.receiptsPerArtifact <= manure.storage.mongodb.MongoStorage.uploadReceiptCapacity,"mongo-upload-capacity")
      case StoreConfig.Memory => Require(rootAuthority.isEmpty,"memory-root-authority-unsupported")
      case StoreConfig.Postgresql => ()
    migrationReceiptDir.foreach(p => Require(p.isAbsolute && dataDir == p.resolve("data"), "bad-envelope"))
  def contentMount(id: String): String = if contentMode == "path" then "/view/" + id else ""
  def contentUrl(id: String,origin: ApiOrigin): String =
    Require(id.matches("[0-9a-f]{32}"), "not-found")
    if contentMode == "path" then origin.value + contentMount(id)
    else
      val suffix = if loopbackDev && contentSuffix == "localhost" then "localhost" else contentSuffix
      val portText = if origin.port == (if origin.scheme == "https" then 443 else 80) then "" else ":" + origin.port
      origin.scheme + "://" + id + "." + suffix + portText

object Config:
  private val defaultFiles = PayloadFiles.Filesystem
  private val defaultNativeMode = "linked"
  private val defaultMigrationBytes = 67108864
  private val defaultMigrationEntries = 1000000
  private def field[A: io.circe.Decoder](c: HCursor,key: String): A = c.get[A](key).getOrElse(throw DomainError("bad-envelope"))
  private def default[A: io.circe.Decoder](c: HCursor,key: String,value: A): A =
    if c.downField(key).focus.isEmpty then value else field[A](c,key)
  private def shell(c: HCursor,key: String): Option[Path] =
    if c.downField(key).focus.contains(Json.Null) then None
    else Some(Path.of(default(c,key,"manure/web/" + (if key == "dashboard_dir" then "dashboard" else if key == "viewer_dir" then "viewer/dist" else "unlock"))))
  /** A closed-key-set object, absent or null meaning `empty`. */
  private def section[A](c: HCursor,key: String,keys: Set[String],empty: A)(read: HCursor => A): A =
    c.get[Option[Json]](key).getOrElse(throw DomainError("bad-envelope")).fold(empty) { value =>
      val s = value.hcursor
      Require(value.isObject && s.keys.exists(_.forall(keys)), "bad-envelope")
      read(s)
    }
  /** A closed-key-set list of objects, absent meaning none. */
  private def objects[A](c: HCursor,key: String,keys: Set[String])(read: HCursor => A): Vector[A] =
    default(c,key,Vector.empty[Json]).map { value =>
      val o = value.hcursor
      Require(value.isObject && o.keys.exists(_.forall(keys)), "bad-envelope")
      read(o)
    }
  /** An object of any keys, absent or null meaning an empty one. */
  private def members(c: HCursor,key: String): io.circe.JsonObject =
    c.get[Option[Json]](key).getOrElse(throw DomainError("bad-envelope")).fold(io.circe.JsonObject.empty)(_.asObject.getOrElse(throw DomainError("bad-envelope")))
  private def identity(c: HCursor): IdentityConfig = IdentityConfig(c.get[Option[String]]("scope").getOrElse(throw DomainError("bad-envelope")),field(c,"subject"))
  /** A rule's attributes, each with its values: one text, or a list of texts. */
  private def asserted(c: HCursor): Vector[(String,Vector[String])] = members(c,"asserted").toVector.map { (attribute,values) =>
    attribute -> values.asString.map(Vector(_)).orElse(values.as[Vector[String]].toOption).getOrElse(throw DomainError("bad-envelope"))
  }
  /** The block of provider sign-in. A provider's `enabled` absent is true, its `label` absent is its name and its
    * `settings` absent are none; they are the kind's, and are handed on as they are. */
  private def signIn(a: HCursor): Option[SignInConfig] =
    section(a,"sso",Set("origin","session_days","otherwise","password_form","providers","rules"),Option.empty[SignInConfig]) { s =>
      Some(SignInConfig(s.get[Option[String]]("origin").getOrElse(throw DomainError("bad-envelope")),
        default(s,"session_days",SignInConfig.StandardSessionDays),default(s,"otherwise",SignInConfig.StandardOtherwise),
        default(s,"password_form",SignInConfig.StandardPasswordForm),
        objects(s,"providers",Set("name","kind","enabled","label","settings")) { p =>
          val name = field[String](p,"name")
          ProviderConfig(name,field(p,"kind"),default(p,"enabled",true),default(p,"label",name),Json.fromJsonObject(members(p,"settings")))
        },
        objects(s,"rules",Set("name","provider","outcome","asserted","identity","everyone")) { r =>
          RuleConfig(field(r,"name"),field(r,"provider"),default(r,"everyone",false),asserted(r),
            section(r,"identity",Set("scope","subject"),Option.empty[IdentityConfig])(i => Some(identity(i))),field(r,"outcome"))
        }))
    }
  private def accounts(c: HCursor,origin: ApiOrigin): Option[AccountsConfig] =
    section(c,"accounts",Set("enabled","key_file","signup","enrollment","issuer","reserved_usernames","sso"),Option.empty[AccountsConfig]) { a =>
      Some(AccountsConfig(field(a,"enabled"),a.get[Option[String]]("key_file").getOrElse(throw DomainError("bad-envelope")).map(Path.of(_)),
        section(a,"signup",Set("enabled","require_approval","max_users"),AccountsConfig.defaultSignup) { s =>
          AccountSignupConfig(default(s,"enabled",false),default(s,"require_approval",true),default(s,"max_users",AccountsConfig.defaultSignup.maxUsers))
        },
        section(a,"enrollment",Set("enabled","ttl_s"),AccountsConfig.defaultEnrollment) { e =>
          AccountEnrollmentConfig(default(e,"enabled",false),default(e,"ttl_s",AccountsConfig.defaultEnrollment.ttlSeconds))
        },
        default(a,"issuer",AccountsConfig.defaultIssuer(origin)),default(a,"reserved_usernames",Vector.empty[String]),signIn(a)))
    }
  /** The required legacy fields have inert values when another store is selected and no `database` was supplied. */
  private val unusedDatabase = JdbcConfig("jdbc:postgresql://localhost:1/unused", "unused", Path.of("/dev/null"),
    JdbcLimits(1,0,1.second,1.second,1.second,1.second,1.second,1.second))

  private[manure] def hasPostgres(config: Config): Boolean = config.database != unusedDatabase

  private def readStartWait(c: HCursor): FiniteDuration =
    DatabaseWait.startWait(default(c,"startWaitMs",DatabaseWait.defaultBound.toMillis)).getOrElse(throw DomainError("bad-envelope"))

  private def postgresql(d: HCursor): (JdbcConfig, FiniteDuration, JdbcPoolSizing) =
    // Historically accepted extra keys and null pool keys. Do not apply the closed key sets of the new sections here.
    val b = d.downField("limits").success.getOrElse(throw DomainError("bad-envelope"))
    val database = JdbcConfig(field(d,"jdbcUrl"),field(d,"user"),Path.of(field[String](d,"passwordFile")),JdbcLimits(
      field(b,"maxConnections"),field(b,"maxQueued"),field[Long](b,"queueTimeoutMs").millis,
      field[Long](b,"connectTimeoutMs").millis,field[Long](b,"statementTimeoutMs").millis,
      field[Long](b,"lockTimeoutMs").millis,field[Long](b,"idleTransactionTimeoutMs").millis,field[Long](b,"socketTimeoutMs").millis))
    val startWait = readStartWait(b)
    def poolKey(key: String): Option[Int] = b.get[Option[Int]](key).getOrElse(throw DomainError("bad-envelope"))
    val pool = JdbcPoolSizing.partitioned(database.limits,poolKey("requestConnections"),poolKey("backgroundConnections"),0).getOrElse(throw DomainError("bad-envelope"))
    (database,startWait,pool)

  /** A closed-key-set object. A present null, unlike absence, is invalid. */
  private def storeSection[A](c: HCursor,key: String,keys: Set[String])(read: HCursor => A): Option[A] =
    c.downField(key).focus.map { json =>
      val s = json.hcursor
      Require(s.keys.exists(_.forall(keys)), "bad-envelope")
      read(s)
    }

  private def clickhouse(c: HCursor): Option[StoreConfig.ClickHouse] =
    storeSection(c,"clickhouse",Set("url","database","user","passwordFile","startWaitMs")) { h =>
      val uri = try URI.create(field[String](h,"url")) catch case _: IllegalArgumentException => throw DomainError("bad-envelope")
      val passwordFile = h.downField("passwordFile").focus.map(_ => Path.of(field[String](h,"passwordFile")))
      StoreConfig.ClickHouse(Endpoint(uri,field(h,"database"),field(h,"user"),passwordFile),readStartWait(h))
    }

  private def mongodb(c: HCursor): Option[StoreConfig.Mongo] =
    storeSection(c,"mongodb",Set("uri","database","login","startWaitMs")) { m =>
      val login = storeSection(m,"login",Set("user","passwordFile","source")) { who =>
        MongoLogin(field(who,"user"),Path.of(field[String](who,"passwordFile")),field(who,"source"))
      }
      StoreConfig.Mongo(MongoEndpoint(field(m,"uri"),field(m,"database"),login),readStartWait(m))
    }

  def load(path: Path): Config =
    val source = ponygirls.runtime.BoundedSecretFile.read(path.toAbsolutePath,1048576)
    decode(CurrentWire.parse(source))

  private[manure] def decode(source: Json): Config =
    val c = source.hcursor
    val known = Set("listen_address","port","data_dir","api_origin","content_mode","content_suffix","loopback_dev","allow_insecure_http","allowed_api_origins","trusted_proxies","users","storage","files","database","clickhouse","mongodb","native_mode","posix_library","dashboard_dir","unlock_shell_dir","viewer_dir","storage_quota_bytes","chunk_bytes","max_file_bytes","max_artifact_bytes","max_files_per_artifact","max_request_body_bytes","max_list_limit","max_connections","request_timeout_s","max_sessions_per_user","max_sessions_global","max_grants_per_artifact","rate_map_max_entries","rate_limit_per_min","unlock_rate_per_min","login_rate_per_min_per_ip","sweep_interval_s","incomplete_session_ttl_s","grant_ttl_s","one_time_grant_ttl_s","embedding","migration_receipt_dir","migration_manifest_max_bytes","migration_manifest_max_entries","root_authority","root_binding","accounts","indexing")
    Require(c.keys.exists(_.forall(known)), "bad-envelope")
    val files = PayloadFiles.choice(default(c,"files",PayloadFiles.word(defaultFiles))).getOrElse(throw DomainError("bad-envelope"))
    if files == PayloadFiles.InStore then
      DirectorySetting.values.find(member => c.downField(member.key).focus.nonEmpty)
        .foreach(member => throw FilesConfigurationFailure.DirectoryOnly(member))
    val users = field[Vector[Json]](c,"users").map { j =>
      val u = j.hcursor
      Require(u.keys.exists(_.forall(Set("id","type","tokens","displayName","enabled","login","passwordHashFile","admin","identities"))), "bad-envelope")
      UserConfig(field(u,"id"),field(u,"type"),default(u,"tokens",Vector.empty[Json]).map { token =>
        val t = token.hcursor; TokenRef(field(t,"id"),Path.of(field[String](t,"hashFile")))
      },default(u,"displayName",""),default(u,"enabled",true),
        u.get[Option[String]]("login").getOrElse(throw DomainError("bad-envelope")),
        u.get[Option[String]]("passwordHashFile").getOrElse(throw DomainError("bad-envelope")).map(Path.of(_)),
        default(u,"admin",false),
        objects(u,"identities",Set("provider","scope","subject"))(i => UserIdentity(field(i,"provider"),identity(i))))
    }
    val l = Limits(default(c,"storage_quota_bytes",21474836480L),default(c,"chunk_bytes",1048576),
      default(c,"max_file_bytes",536870912L),default(c,"max_artifact_bytes",2147483648L),default(c,"max_files_per_artifact",10000),
      default(c,"max_request_body_bytes",4194304),default(c,"max_list_limit",200),default(c,"max_sessions_per_user",10),
      default(c,"max_sessions_global",1000),default(c,"max_grants_per_artifact",10000),default(c,"incomplete_session_ttl_s",86400L),
      default(c,"grant_ttl_s",86400L),default(c,"one_time_grant_ttl_s",60L))
    val storage = Store.choice(default(c,"storage",Store.word(Store.Postgres))).getOrElse(throw DomainError("bad-envelope"))
    val pg = c.downField("database").focus.map(json => postgresql(json.hcursor))
    val ch = clickhouse(c)
    val mongo = mongodb(c)
    val store: StoreConfig = storage match
      case Store.Postgres =>
        Require(pg.nonEmpty,"bad-envelope")
        StoreConfig.Postgresql
      case Store.ClickHouse => ch.getOrElse(throw DomainError("bad-envelope"))
      case Store.Mongo => mongo.getOrElse(throw DomainError("bad-envelope"))
      case Store.Memory => StoreConfig.Memory
    // Like Blabber, validate every section present, not just the one that will be opened.
    ch.filterNot(_ == store).foreach(_.validate())
    mongo.filterNot(_ == store).foreach(_.validate())
    val (database,startWait,pool) = pg.getOrElse((unusedDatabase,DatabaseWait.defaultBound,JdbcPoolSizing.compatible(unusedDatabase.limits)))
    val embedding = c.get[Option[Json]]("embedding").getOrElse(throw DomainError("bad-envelope")).map { value =>
      Require(value.isObject, "bad-envelope")
      val e = value.hcursor
      // A key is stated when the block holds it with a value: absent and null are the same, as for `embedding` itself.
      def stated(key: String): Boolean = e.downField(key).focus.exists(!_.isNull)
      val identity = (stated(EmbeddingIdentity.ManifestKey),EmbeddingIdentity.DeclaredKeys.exists(stated)) match
        case (true,false) => EmbeddingIdentity.Reported(field(e,EmbeddingIdentity.ManifestKey))
        case (false,true) => EmbeddingIdentity.Declared(EmbeddingSpace(field(e,"model"),field(e,"revision"),field(e,"dimensions"),
          field(e,"sendDimensions"),field(e,"queryPrefix"),field(e,"documentPrefix"),field(e,"normalization")))
        case _ => throw DomainError(EmbeddingIdentity.Refused)
      val transport = EmbeddingTransport(field(e,"operationUrl"),field(e,"credentialFile"),field[Long](e,"deadlineMs").millis,
        field(e,"maxResponseBytes"),field(e,"maxBatch"),field(e,"maxInputBytes"),field(e,"maxRequestBytes"))
      EmbeddingSettings(transport,identity,field(e,"maxConcurrent"),field(e,"maxQueued"),field(e,"batchSize"),field(e,"leaseSeconds"),field[Long](e,"pollIntervalMs").millis)
    }
    val apiOrigin = ApiOrigin.parse(field(c,"api_origin"))
    val indexingPolicy = IndexingPolicy.decode(c).getOrElse(throw DomainError("bad-envelope"))
    val payloadDirectory = Option.when(files == PayloadFiles.Filesystem)(Path.of(field[String](c,"data_dir")))
    val config = Config(default(c,"listen_address","127.0.0.1"),default(c,"port",47329),payloadDirectory,
      apiOrigin,default(c,"content_mode","subdomain"),default(c,"content_suffix",""),default(c,"loopback_dev",false),
      default(c,"allow_insecure_http",false),default(c,"allowed_api_origins",Vector.empty[String]).map(ApiOrigin.parse),
      default(c,"trusted_proxies",Vector("127.0.0.1/32","::1/128")).map(Network.apply),users,l,database,startWait,pool,
      default(c,"native_mode",defaultNativeMode),c.get[Option[String]]("posix_library").getOrElse(throw DomainError("bad-envelope")),
      shell(c,"dashboard_dir"),shell(c,"unlock_shell_dir"),default(c,"max_connections",128),default[Long](c,"request_timeout_s",30L).seconds,
      default[Long](c,"sweep_interval_s",300L).seconds,default(c,"rate_map_max_entries",4096),default(c,"rate_limit_per_min",600),
      default(c,"unlock_rate_per_min",10),default(c,"login_rate_per_min_per_ip",10),embedding,c.get[Option[String]]("migration_receipt_dir").getOrElse(throw DomainError("bad-envelope")).map(Path.of(_)),default(c,"migration_manifest_max_bytes",defaultMigrationBytes),default(c,"migration_manifest_max_entries",defaultMigrationEntries),c.get[Option[Json]]("root_authority").getOrElse(throw DomainError("bad-envelope")).map(KubernetesRootConfig.parse),shell(c,"viewer_dir"),c.downField("root_binding").focus.map(RootBindingMode.parse).getOrElse(RootBindingMode.Strict),
      accounts(c,apiOrigin),indexingPolicy,store,files)
    config.validate(); config
