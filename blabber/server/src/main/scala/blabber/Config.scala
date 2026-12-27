package blabber

import blabber.auth.AuthConfig
import blabber.domain.{ConfigFault, Limits, LiveLimits}
import blabber.application.SearchService
import blabber.retrieval.{MessageProjection, ProjectionPolicy}
import io.circe.{Decoder, HCursor, Json}
import java.nio.file.{Files, LinkOption, Path, StandardOpenOption}
import ponygirls.auth.{ImperativePolicy, IndexingPolicy}
import ponygirls.auth.boundary.{DeclaredIdentityConfig, DeclaredTokenConfig, DeclaredUserConfig, IdentityConfig, ImperativeAccountsConfig, ProviderConfig,
  RuleConfig, SignInConfig}
import ponygirls.clickhouse.{ClickHouseWait, Endpoint}
import ponygirls.losslessjson.LosslessJson
import ponygirls.mongodb.{MongoEndpoint, MongoLogin}
import ponygirls.retrieval.{EmbeddingCodec, EmbeddingEndpoint, EmbeddingManifest, EmbeddingTransport, HttpEmbeddingService, RetrievalError}
import ponygirls.runtime.{DatabaseWait, JdbcConfig, JdbcLimits, JdbcPoolSizing}
import ponygirls.storage.Store
import scala.concurrent.duration.*

final case class RetentionConfig(defaultDays: Int, sweepInterval: FiniteDuration)
/** `othersDirect`: whether an administrator on a browser session may ask to read direct messages between other
  * accounts (`othersDirect` of a history request). */
final case class AdministratorsConfig(othersDirect: Boolean)
/** The embedding endpoint of a server (`retrieval.embedding`), by who states the identity of what it serves. The two
  * kinds have the same members for how the operation is reached and bounded; one never stands in for the other. */
enum EmbeddingConfig {
  /** The configuration declares the identity: `endpoint` reaches the operation and states its embedding space (the
    * members `model`, `revision`, `dimensions`, `sendDimensions`, `documentPrefix`, `queryPrefix`, `normalization`).
    * Nothing is asked of the endpoint and no answer is checked for a stamp. */
  case Declared(endpoint: EmbeddingEndpoint)
  /** The service reports the identity: `transport` reaches the operation, and `manifestUrl`, of the operation's
    * scheme, host and port, is where the service publishes its manifest. The embedding space is the manifest's. */
  case Reported(transport: EmbeddingTransport, manifestUrl: String)
}
/** The search index and its embedding worker. `embedding`: the endpoint, or none (lexical search only, nothing leaves the
  * machine). `maxConcurrent`, `maxQueued`: the endpoint client's admission; `batchSize`: chunks per request of the worker;
  * `leaseSeconds`, `pollInterval`: the worker's claim lease and its wait when idle or after a failure. */
final case class RetrievalConfig(policy: ProjectionPolicy, embedding: Option[EmbeddingConfig], maxConcurrent: Int, maxQueued: Int, batchSize: Int,
  leaseSeconds: Int, pollInterval: FiniteDuration)
/** The section `database`: a PostgreSQL database, how long a start waits for it and the process's pool. */
final case class PostgresqlConfig(database: JdbcConfig, startWait: FiniteDuration, pool: JdbcPoolSizing)
/** The section `clickhouse`: the HTTP interface of a ClickHouse server, the database on it, which must exist, who asks,
  * and how long a start waits for it. The engine's bounds are not configured: they are its production values. */
final case class ClickHouseConfig(endpoint: Endpoint, startWait: FiniteDuration)
/** The section `mongodb`: one database of a replica set, and the bound of its start wait. */
final case class MongodbConfig(endpoint: MongoEndpoint, startWait: FiniteDuration) {
  override def toString: String = "MongodbConfig(<redacted>)"
}
/** The store a server keeps its state in, by the key `storage`, with that store's section. */
enum StoreConfig {
  case Postgresql(section: PostgresqlConfig)
  case ClickHouse(section: ClickHouseConfig)
  case Mongodb(section: MongodbConfig)
  /** No section: the state lives in the process. */
  case Memory
}
/** `store`: the selected store. `postgresql`, `clickhouse` and `mongodb`: the sections `database`, `clickhouse` and `mongodb` as the file has
  * them, each validated when it is present whichever store is selected (a tool that reads both stores takes them from
  * one file); the selected store's section is always present. */
final case class Config(
  listenHost: String,
  listenPort: Int,
  maxConnections: Int,
  /** The dashboard's files (design 7.1), or none: the server then serves no page. */
  webRoot: Option[Path],
  store: StoreConfig,
  postgresql: Option[PostgresqlConfig],
  clickhouse: Option[ClickHouseConfig],
  mongodb: Option[MongodbConfig],
  auth: AuthConfig,
  authReload: FiniteDuration,
  limits: Limits,
  live: LiveLimits,
  presenceWindow: FiniteDuration,
  retention: RetentionConfig,
  administrators: AdministratorsConfig,
  indexing: IndexingPolicy,
  retrieval: RetrievalConfig
)

/** Every member is required and no other member is accepted. The optional ones: those the shared database runtime
  * defines (`database.limits.startWaitMs`, `requestConnections`, `backgroundConnections`); `storage`, without which
  * the store is PostgreSQL; the sections of the stores that are not selected, validated when present; `passwordFile` and `startWaitMs` in
  * `clickhouse`; `login` and `startWaitMs` in `mongodb`; `auth.accounts.sso` (provider sign-in: without it there is none), in it
  * `origin`, `sessionDays`, `otherwise` and `passwordForm`, in a rule its one subject (`everyone`, `asserted` or `identity`), and
  * `identities` of a user with the `scope` of an identity. An object
  * `retrieval.embedding` has the members of one of its two kinds ([[EmbeddingConfig]]): those that state the identity,
  * or `manifestUrl`, never both and never neither. Credential files are named by absolute paths. A failure names the
  * member, never a value. */
object Config {
  /** The values of the key `storage` are the words of [[Store]]'s axis that name a store this service has; without the
    * key a server keeps its state in PostgreSQL. */
  private val Stores: Set[Store.AxisChoiceDef] = Set(Store.Memory, Store.Postgres, Store.ClickHouse, Store.Mongo)
  private val MaxConfigBytes = 1024 * 1024
  /** A pull must end before Ember's idle timeout (60 s by default) closes its connection. */
  val MaxPullWait: FiniteDuration = 50.seconds
  /** The bounds of `live`. A frame bound leaves room for a ping naming a room; the queued bytes hold several of the
    * largest frames the server queues (a pong echoes a nonce of at most 64 characters). */
  val MaxLiveSockets = 1024
  val MinLiveFrameBytes = 256
  val MaxLiveFrameBytes = 65536
  val MaxLiveQueuedFrames = 1024
  val MinLiveQueuedBytes = 1024
  val MaxLiveQueuedBytes = 16 * 1024 * 1024
  /** The bounds of `retrieval`, those of the shared library's worker and of Haystack's configuration. */
  val MaxEmbeddingConcurrent = 32
  val MaxEmbeddingQueued = 1024
  val MaxBatchSize = 1024
  val MinLeaseSeconds = 3
  val MaxLeaseSeconds = 86400
  /** The members of `retrieval.embedding` that state the identity of what the endpoint serves, the members of its
    * embedding space: a declared identity has them all, a reported one none of them. */
  val EmbeddingIdentityMembers: Vector[String] = Vector("model", "revision", "dimensions", "sendDimensions", "documentPrefix", "queryPrefix", "normalization")
  /** The one member of a reported identity: where the service publishes its manifest. */
  val ManifestUrlMember = "manifestUrl"
  /** The members that say how the embedding operation is reached and bounded, whoever states the identity. */
  private val EmbeddingTransportMembers = Set("operationUrl", "credentialFile", "deadlineMs", "maxResponseBytes", "maxBatch", "maxInputBytes", "maxRequestBytes")
  /** What refuses a `retrieval.embedding` that states both kinds of identity, or neither: the members, never a value. */
  val EmbeddingKinds: String = s"retrieval.embedding: either $ManifestUrlMember (the service reports its identity) or " +
    s"${EmbeddingIdentityMembers.mkString(", ")} (the configuration declares it)"
  /** The bounds of `authReloadMs`, those of Haystack's configuration. */
  val MinAuthReloadMs = 100
  val MaxAuthReloadMs = 60000
  /** The bounds of `auth.accounts.enrollment.ttlSeconds`, the shared imperative core's. */
  private val MinEnrollmentTtlSeconds = ImperativePolicy.MinimumEnrollmentTtl.getSeconds.toInt
  private val MaxEnrollmentTtlSeconds = ImperativePolicy.MaximumEnrollmentTtl.getSeconds.toInt

  private def fail(member: String): Nothing = throw ConfigFault("invalid configuration: " + member)
  /** One object of the configuration; `path` names it in failures. */
  private final class Section(cursor: HCursor, path: String, required: Set[String], optional: Set[String]) {
    private val keys = cursor.keys.fold(fail(path))(_.toSet)
    (required -- keys).headOption.foreach(missing => fail(path + missing))
    (keys -- required -- optional).headOption.foreach(_ => fail(path + "(unknown member)"))

    private def get[A: Decoder](key: String): A = cursor.get[A](key).getOrElse(fail(path + key))
    def string(key: String): String = get[String](key)
    def boolean(key: String): Boolean = get[Boolean](key)
    /** A member that is a string or null. */
    def optionalString(key: String): Option[String] = get[Option[String]](key)
    def strings(key: String): Vector[String] = get[Vector[String]](key)
    /** The names of the members of the member `key`, an object. */
    def names(key: String): Set[String] = cursor.downField(key).keys.fold(fail(path + key))(_.toSet)
    /** Whether the member is null; a member that is neither null nor an object is refused by its name. */
    def nullable(key: String): Boolean = cursor.downField(key).focus match {
      case Some(value) if value.isNull => true
      case Some(value) if value.isObject => false
      case _ => fail(path + key)
    }
    def absolutePath(key: String): String = {
      val value = string(key)
      if (!value.startsWith("/")) fail(path + key)
      value
    }
    /** An absolute path, or null. */
    def optionalAbsolutePath(key: String): Option[String] = {
      val value = optionalString(key)
      if (value.exists(!_.startsWith("/"))) fail(path + key)
      value
    }
    def int(key: String, min: Int, max: Int): Int = {
      if (!cursor.downField(key).focus.exists(_.isNumber)) fail(path + key)
      val value = get[Int](key)
      if (value < min || value > max) fail(path + key)
      value
    }
    def millis(key: String, min: Int, max: Int): FiniteDuration = int(key, min, max).millis
    def optionalInt(key: String, min: Int, max: Int): Option[Int] = Option.when(keys(key))(int(key, min, max))
    /** A member as it is written, for a reader of its own (the settings of a provider's kind). */
    def json(key: String): Json = get[Json](key)
    /** The members of the member `key`, an object, each a string or a list of strings: the name with its strings. */
    def stringLists(key: String): Vector[(String, Vector[String])] =
      cursor.downField(key).focus.flatMap(_.asObject).fold(fail(path + key))(_.toVector.map((name, value) =>
        name -> value.asString.map(Vector(_)).orElse(value.as[Vector[String]].toOption).getOrElse(fail(path + key))))
    /** Whether the object has the member, whatever its value. */
    def has(key: String): Boolean = keys(key)
    def section(key: String, required: Set[String], optional: Set[String]): Section =
      new Section(cursor.downField(key).success.getOrElse(fail(path + key)), path + key + ".", required, optional)
    def sections(key: String, required: Set[String], optional: Set[String] = Set.empty): Vector[Section] =
      get[Vector[Json]](key).zipWithIndex.map((raw, index) => new Section(raw.hcursor, s"$path$key[$index].", required, optional))
  }

  /** The sizes of the shared client's requests and answers, by bounded integer arithmetic (F9): the envelope and each
    * prefix are serialised once, the variable text is counted, never built. */
  object EmbeddingSizes {
    /** JSON escapes a control character as six bytes, the most any byte of text takes. */
    val EscapedByteBytes = 6L
    /** The most UTF-8 bytes of one UTF-16 unit (three; a surrogate pair is four for two units). */
    val Utf8BytesPerUnit = 3L
    private def utf8(text: String): Long = text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length.toLong
    /** A JSON string's serialised bytes, quotes included. */
    private def string(text: String): Long = utf8(Json.fromString(text).noSpaces)
    /** A request of `inputs` inputs whose serialised strings take `inputBytes` in all. */
    private def request(endpoint: EmbeddingEndpoint, inputs: Long, inputBytes: Long): Long =
      utf8(EmbeddingCodec.payload(endpoint.model, Nil, endpoint.dimensions, endpoint.sendDimensions).noSpaces) + inputBytes + (inputs - 1).max(0L)
    /** The largest document request: `batchSize` chunks of `maxChunkBytes` control characters, each after the prefix. */
    def worstDocumentRequest(endpoint: EmbeddingEndpoint, maxChunkBytes: Int, batchSize: Int): Long =
      request(endpoint, batchSize.toLong, batchSize.toLong * (string(endpoint.documentPrefix) + EscapedByteBytes * maxChunkBytes))
    /** The largest query request: one query of `queryUnits` control characters after the prefix. */
    def worstQueryRequest(endpoint: EmbeddingEndpoint, queryUnits: Int): Long =
      request(endpoint, 1L, string(endpoint.queryPrefix) + EscapedByteBytes * queryUnits)
    /** The UTF-8 bytes of the largest query input, prefix included. */
    def worstQueryInput(endpoint: EmbeddingEndpoint, queryUnits: Int): Long = utf8(endpoint.queryPrefix) + Utf8BytesPerUnit * queryUnits
    /** The smallest answer the shared client decodes for `inputs` inputs: `{"data":[...]}` of one object per input,
      * `{"index":i,"embedding":[1,0,...]}` with the configured number of dimensions. */
    def smallestAnswer(endpoint: EmbeddingEndpoint, inputs: Int): Long = {
      val vector = 2L * endpoint.dimensions - 1
      val items = (0 until inputs).iterator.map(i => utf8(s"""{"index":$i,"embedding":[]}""") + vector).sum
      utf8("""{"data":[]}""") + items + (inputs - 1).max(0)
    }
  }

  /** What the settings ask of the identity an endpoint works under, its prefixes and its dimensions, each refused by
    * the member that is too small: every chunk with the document prefix fits one input and every batch one request
    * (otherwise it is retried for ever); every legal query fits one input and one request, and the smallest decodable
    * answer of a full batch fits the response bound (F8). A declared identity is asked where the configuration is read
    * ([[load]]); a reported one at start, once the manifest the server goes on with is known (`IndexStart`), by the
    * same rule and with the same failure. */
  def fits(endpoint: EmbeddingEndpoint, policy: ProjectionPolicy, batchSize: Int): Unit = {
    if (policy.maxChunkBytes + endpoint.documentPrefix.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > endpoint.maxInputBytes) fail("retrieval.maxChunkBytes")
    if (EmbeddingSizes.worstDocumentRequest(endpoint, policy.maxChunkBytes, batchSize) > endpoint.maxRequestBytes) fail("retrieval.embedding.maxRequestBytes")
    if (EmbeddingSizes.worstQueryInput(endpoint, SearchService.MaxQueryUnits) > endpoint.maxInputBytes) fail("retrieval.embedding.maxInputBytes")
    if (EmbeddingSizes.worstQueryRequest(endpoint, SearchService.MaxQueryUnits) > endpoint.maxRequestBytes) fail("retrieval.embedding.maxRequestBytes")
    if (EmbeddingSizes.smallestAnswer(endpoint, batchSize) > endpoint.maxResponseBytes) fail("retrieval.embedding.maxResponseBytes")
  }

  /** Read at start and again by every reload: the file after its symbolic links (an operator's managed link is followed
    * at each read) must be a regular file, opened without following a link and read to a bound, so that a FIFO or a
    * device put in its place is refused without being opened and cannot hold the reload. */
  def load(path: Path): Config = {
    val bytes = try {
      val resolved = path.toAbsolutePath.toRealPath()
      if (!Files.isRegularFile(resolved, LinkOption.NOFOLLOW_LINKS)) throw ConfigFault("configuration file is not a regular file")
      val stream = Files.newInputStream(resolved, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)
      try stream.readNBytes(MaxConfigBytes + 1) finally stream.close()
    } catch { case _: java.io.IOException => throw ConfigFault("unreadable configuration file") }
    if (bytes.length > MaxConfigBytes) throw ConfigFault("configuration file too large")
    val json = LosslessJson.parseUtf8(bytes, LosslessJson.StandardLimits).toOption.flatMap(value => io.circe.parser.parse(LosslessJson.encode(value)).toOption)
      .getOrElse(throw ConfigFault("configuration is not valid JSON"))
    // The selector is read first: it decides which section is required. Without the key the store is PostgreSQL and
    // the members required are those of a configuration that has never named a store.
    val storage = json.hcursor.downField("storage").focus.fold(Store.Postgres)(_.asString.flatMap(Store.choice).filter(Stores.contains).getOrElse(fail("storage")))
    // The sections of the stores that are not selected are optional; a memory store has none of its own.
    val selected = Map[Store.AxisChoiceDef, Set[String]](Store.Postgres -> Set("database"), Store.ClickHouse -> Set("clickhouse"), Store.Mongo -> Set("mongodb"), Store.Memory -> Set.empty)(storage)
    val other = Set("database", "clickhouse", "mongodb") -- selected
    val root = new Section(json.hcursor, "", Set("listenHost", "listenPort", "maxConnections", "webRoot", "auth", "authReloadMs", "limits", "live",
      "presenceWindowMs", "retention", "administrators", "indexing", "retrieval") ++ selected, Set("storage") ++ other)

    val host = root.string("listenHost")
    if (com.comcast.ip4s.Host.fromString(host).isEmpty) fail("listenHost")
    // An absolute path of a directory (the package's web root), or null.
    val webRoot = root.optionalAbsolutePath("webRoot").map(Path.of(_))
    if (webRoot.exists(path => !Files.isDirectory(path))) fail("webRoot")
    val hour = 3600000
    // A section that is present is read and validated, whichever store is selected.
    val postgresql = Option.when(root.has("database")) {
      val d = root.section("database", Set("jdbcUrl", "user", "passwordFile", "limits"), Set.empty)
      val l = d.section("limits", Set("maxConnections", "maxQueued", "queueTimeoutMs", "connectTimeoutMs", "statementTimeoutMs", "lockTimeoutMs",
        "idleTransactionTimeoutMs", "socketTimeoutMs"), Set("startWaitMs", "requestConnections", "backgroundConnections"))
      val database = JdbcConfig(d.string("jdbcUrl"), d.string("user"), Path.of(d.string("passwordFile")), JdbcLimits(
        l.int("maxConnections", 1, 1024), l.int("maxQueued", 0, 65536), l.millis("queueTimeoutMs", 1, 600000), l.millis("connectTimeoutMs", 1, hour),
        l.millis("statementTimeoutMs", 1, hour), l.millis("lockTimeoutMs", 1, hour), l.millis("idleTransactionTimeoutMs", 1, hour), l.millis("socketTimeoutMs", 1, hour)))
      try database.validate() catch { case _: IllegalArgumentException | _: ponygirls.runtime.RuntimeFailure => fail("database") }
      val startWait = l.optionalInt("startWaitMs", 1, hour).fold(DatabaseWait.defaultBound)(ms => DatabaseWait.startWait(ms.toLong).getOrElse(fail("database.limits.startWaitMs")))
      val pool = JdbcPoolSizing.partitioned(database.limits, l.optionalInt("requestConnections", 1, 1024), l.optionalInt("backgroundConnections", 0, 1024), 0)
        .getOrElse(fail("database.limits.requestConnections"))
      PostgresqlConfig(database, startWait, pool)
    }
    val clickhouse = Option.when(root.has("clickhouse")) {
      // No other member: a misspelt optional one would be a server asked without its password, or waited for otherwise
      // than was written.
      val h = root.section("clickhouse", Set("url", "database", "user"), Set("passwordFile", "startWaitMs"))
      val uri = try new java.net.URI(h.string("url")) catch { case _: java.net.URISyntaxException => fail("clickhouse.url") }
      if (uri.getPort == 0 || uri.getPort > 65535) fail("clickhouse.url")
      val endpoint = Endpoint(uri, h.string("database"), h.string("user"), Option.when(h.has("passwordFile"))(Path.of(h.absolutePath("passwordFile"))))
      // The engine's own rules for an endpoint (an `http` or `https` URL of a host without credentials, query or path; a
      // database it can name in a statement; a user an HTTP header carries; an absolute password file), asked of one
      // member at a time beside members that keep them, so that the failure names the member.
      val sound = Endpoint(java.net.URI.create("http://localhost"), "blabber", "blabber", None)
      Vector("url" -> sound.copy(uri = endpoint.uri), "database" -> sound.copy(database = endpoint.database), "user" -> sound.copy(user = endpoint.user),
        "passwordFile" -> sound.copy(passwordFile = endpoint.passwordFile)).foreach { (member, probe) =>
        try probe.validate() catch { case _: IllegalArgumentException => fail("clickhouse." + member) }
      }
      ClickHouseConfig(endpoint, h.optionalInt("startWaitMs", 1, hour).fold(ClickHouseWait.defaultBound)(ms =>
        ClickHouseWait.startWait(ms.toLong).getOrElse(fail("clickhouse.startWaitMs"))))
    }
    val mongodb = Option.when(root.has("mongodb")) {
      val m = root.section("mongodb", Set("uri", "database"), Set("login", "startWaitMs"))
      val login = Option.when(m.has("login")) {
        val l = m.section("login", Set("user", "passwordFile", "source"), Set.empty)
        MongoLogin(l.string("user"), Path.of(l.absolutePath("passwordFile")), l.string("source"))
      }
      val endpoint = MongoEndpoint(m.string("uri"), m.string("database"), login)
      val sound = MongoEndpoint("mongodb://127.0.0.1/?replicaSet=blabber", "blabber", None)
      def validate(member: String, probe: MongoEndpoint): Unit =
        try probe.validate() catch { case _: IllegalArgumentException => fail(member) }
      validate("mongodb.uri", sound.copy(uri = endpoint.uri))
      validate("mongodb.database", sound.copy(database = endpoint.database))
      validate("mongodb.login", sound.copy(login = login))
      MongodbConfig(endpoint, m.optionalInt("startWaitMs", 1, hour).fold(DatabaseWait.defaultBound)(ms =>
        DatabaseWait.startWait(ms.toLong).getOrElse(fail("mongodb.startWaitMs"))))
    }
    // The root's members hold the selected store's section.
    val store = storage match {
      case Store.Mongo => StoreConfig.Mongodb(mongodb.getOrElse(fail("mongodb")))
      case Store.ClickHouse => StoreConfig.ClickHouse(clickhouse.getOrElse(fail("clickhouse")))
      case Store.Memory => StoreConfig.Memory
      case _ => StoreConfig.Postgresql(postgresql.getOrElse(fail("database")))
    }

    // Design 4.2: Haystack's shape and key style, with Blabber's `reinstatedIds`; every member required (null where a value may be absent).
    val au = root.section("auth", Set("users", "reinstatedIds", "cookieSecure", "allowedHosts", "allowedOrigins", "insecureHttpOrigins", "accounts"), Set.empty)
    val declared = au.sections("users", Set("id", "type", "displayName", "login", "passwordHashFile", "admin", "enabled", "tokens"), Set("identities"))
    val users = declared.map { u =>
      DeclaredUserConfig(u.string("id"), u.string("type"), u.string("displayName"), u.sections("tokens", Set("id", "hashFile"))
        .map(t => DeclaredTokenConfig(t.string("id"), t.absolutePath("hashFile"))), u.optionalString("login"), u.optionalAbsolutePath("passwordHashFile"),
        u.boolean("enabled"), u.boolean("admin"))
    }
    def identity(i: Section): IdentityConfig = IdentityConfig(Option.when(i.has("scope"))(i.string("scope")), i.string("subject"))
    // Provider sign-in (`auth.accounts.sso`, and `identities` of a user): read here as written, judged by the shared
    // loader where the accounts are loaded (`BlabberAuth`). Without the members a configuration is read as before.
    val identities = declared.flatMap(u => if (u.has("identities")) u.sections("identities", Set("provider", "subject"), Set("scope"))
      .map(i => DeclaredIdentityConfig(u.string("id"), i.string("provider"), identity(i))) else Vector.empty)
    val ac = au.section("accounts", Set("enabled", "keyFile", "signup", "enrollment", "issuer", "reservedUsernames"), Set("sso"))
    val sso = Option.when(ac.has("sso")) {
      val s = ac.section("sso", Set("providers", "rules"), Set("origin", "sessionDays", "otherwise", "passwordForm"))
      val providers = s.sections("providers", Set("name", "kind", "enabled", "label", "settings"))
        .map(p => ProviderConfig(p.string("name"), p.string("kind"), p.boolean("enabled"), p.string("label"), p.json("settings")))
      val rules = s.sections("rules", Set("name", "provider", "outcome"), Set("everyone", "asserted", "identity")).map { r =>
        RuleConfig(r.string("name"), r.string("provider"), r.has("everyone") && r.boolean("everyone"),
          if (r.has("asserted")) r.stringLists("asserted") else Vector.empty,
          Option.when(r.has("identity"))(identity(r.section("identity", Set("subject"), Set("scope")))), r.string("outcome"))
      }
      // The ranges are the shared loader's: here a number is only required to be one.
      SignInConfig(Option.when(s.has("origin"))(s.string("origin")), s.optionalInt("sessionDays", Int.MinValue, Int.MaxValue).getOrElse(SignInConfig.StandardSessionDays),
        if (s.has("otherwise")) s.string("otherwise") else SignInConfig.StandardOtherwise,
        if (s.has("passwordForm")) s.string("passwordForm") else SignInConfig.StandardPasswordForm, providers, rules)
    }
    val su = ac.section("signup", Set("enabled", "requireApproval", "maxUsers"), Set.empty)
    val en = ac.section("enrollment", Set("enabled", "ttlSeconds"), Set.empty)
    val accounts = ImperativeAccountsConfig(ac.boolean("enabled"), ac.optionalAbsolutePath("keyFile"), su.boolean("enabled"), su.boolean("requireApproval"),
      su.int("maxUsers", 1, ImperativePolicy.HardUserCeiling), en.boolean("enabled"), en.int("ttlSeconds", MinEnrollmentTtlSeconds, MaxEnrollmentTtlSeconds).toLong,
      ac.optionalString("issuer"), ac.strings("reservedUsernames"))
    val auth = AuthConfig(users, au.strings("reinstatedIds"), au.boolean("cookieSecure"), au.strings("allowedHosts"), au.strings("allowedOrigins"),
      au.strings("insecureHttpOrigins"), accounts, sso, identities)

    val m = root.section("limits", Set("bodyBytes", "recipients", "participantsPerRoom", "postsPerMinute", "duplicateWindowMs", "pullMaxWaitMs",
      "pullMaxLimit", "historyMaxLimit"), Set.empty)
    val limits = Limits(m.int("bodyBytes", 1, Limits.MaxBodyBytes), m.int("recipients", 1, Limits.MaxRecipients), m.int("participantsPerRoom", 2, Limits.MaxParticipantsPerRoom),
      m.int("postsPerMinute", 1, 6000), m.millis("duplicateWindowMs", 1, hour), m.millis("pullMaxWaitMs", 0, MaxPullWait.toMillis.toInt),
      m.int("pullMaxLimit", 1, 1000), m.int("historyMaxLimit", 1, 1000))
    val v = root.section("live", Set("socketsPerAccount", "socketsPerSession", "frameBytes", "queuedFrames", "queuedBytes"), Set.empty)
    val socketsPerSession = v.int("socketsPerSession", 1, MaxLiveSockets)
    // A session's sockets are the account's: an account limit below the session limit would make the latter unreachable.
    val live = LiveLimits(v.int("socketsPerAccount", socketsPerSession, MaxLiveSockets), socketsPerSession, v.int("frameBytes", MinLiveFrameBytes, MaxLiveFrameBytes),
      v.int("queuedFrames", 1, MaxLiveQueuedFrames), v.int("queuedBytes", MinLiveQueuedBytes, MaxLiveQueuedBytes))
    val r = root.section("retention", Set("defaultDays", "sweepIntervalMs"), Set.empty)
    val a = root.section("administrators", Set("othersDirect"), Set.empty)
    val ix = root.section("indexing", Set("defaultEnabled", "allowOptIn", "allowOptOut"), Set.empty)
    val indexing = IndexingPolicy(ix.boolean("defaultEnabled"), ix.boolean("allowOptIn"), ix.boolean("allowOptOut"))
    val q = root.section("retrieval", Set("maxChunkBytes", "embedding", "maxConcurrent", "maxQueued", "batchSize", "leaseSeconds", "pollIntervalMs"), Set.empty)
    val policy = ProjectionPolicy(q.int("maxChunkBytes", ProjectionPolicy.MinChunkBytes, ProjectionPolicy.MaxChunkBytes))
    // Every body the limits admit is cut into chunks the library accepts in one source: a post never fails for indexing.
    if (MessageProjection.maxChunks(limits.bodyBytes, policy.maxChunkBytes) > MessageProjection.MaxSourceChunks) fail("retrieval.maxChunkBytes")
    val batchSize = q.int("batchSize", 1, MaxBatchSize)
    val embedding = Option.unless(q.nullable("embedding")) {
      // The kind is read first: it decides which members are required. A block that names where a manifest is
      // published states nothing of the identity itself, and a block that does not states all of it.
      val stated = q.names("embedding")
      val reported = stated(ManifestUrlMember)
      if (reported == stated.exists(EmbeddingIdentityMembers.contains)) fail(EmbeddingKinds)
      val e = q.section("embedding", EmbeddingTransportMembers ++ (if (reported) Set(ManifestUrlMember) else EmbeddingIdentityMembers), Set.empty)
      if (reported) {
        val transport = EmbeddingTransport(e.string("operationUrl"), e.absolutePath("credentialFile"), e.millis("deadlineMs", 1, 24 * hour),
          e.int("maxResponseBytes", 1, Int.MaxValue), e.int("maxBatch", 1, Int.MaxValue), e.int("maxInputBytes", 1, Int.MaxValue), e.int("maxRequestBytes", 1, Int.MaxValue))
        try transport.validate() catch { case _: RetrievalError => fail("retrieval.embedding") }
        // What the shared service refuses of a reported configuration, refused here and not first at the start: with
        // the transport within its bounds, a manifest URL that is no full HTTP URL or is not of the operation's
        // origin (the credential of the operation is sent to it).
        val manifestUrl = e.string(ManifestUrlMember)
        try HttpEmbeddingService.check(transport, manifestUrl) catch { case _: RetrievalError => fail("retrieval.embedding." + ManifestUrlMember) }
        if (batchSize > transport.maxBatch) fail("retrieval.batchSize")
        // What depends on the prefixes and the dimensions is asked at start, of the manifest the server goes on with.
        EmbeddingConfig.Reported(transport, manifestUrl)
      } else {
        val endpoint = EmbeddingEndpoint(e.string("operationUrl"), e.string("model"), e.string("revision"), e.int("dimensions", 1, Int.MaxValue),
          e.boolean("sendDimensions"), e.string("documentPrefix"), e.string("queryPrefix"), e.string("normalization"), e.absolutePath("credentialFile"),
          e.millis("deadlineMs", 1, 24 * hour), e.int("maxResponseBytes", 1, Int.MaxValue), e.int("maxBatch", 1, Int.MaxValue), e.int("maxInputBytes", 1, Int.MaxValue),
          e.int("maxRequestBytes", 1, Int.MaxValue))
        try endpoint.validate() catch { case _: RetrievalError => fail("retrieval.embedding") }
        if (batchSize > endpoint.maxBatch) fail("retrieval.batchSize")
        fits(endpoint, policy, batchSize)
        // A declared identity is within the bounds of a manifest, as a reported one is: it is adopted as one. Asked
        // after the sizes, which name the member that is too small for a prefix.
        try EmbeddingManifest(endpoint.space, None).validate() catch { case _: RetrievalError => fail("retrieval.embedding") }
        EmbeddingConfig.Declared(endpoint)
      }
    }
    val retrieval = RetrievalConfig(policy, embedding, q.int("maxConcurrent", 1, MaxEmbeddingConcurrent), q.int("maxQueued", 0, MaxEmbeddingQueued), batchSize,
      q.int("leaseSeconds", MinLeaseSeconds, MaxLeaseSeconds), q.millis("pollIntervalMs", 1, hour))
    Config(host, root.int("listenPort", 1, 65535), root.int("maxConnections", 1, 65536), webRoot, store, postgresql, clickhouse, mongodb, auth,
      root.millis("authReloadMs", MinAuthReloadMs, MaxAuthReloadMs), limits, live,
      root.millis("presenceWindowMs", 1000, hour), RetentionConfig(r.int("defaultDays", 1, 3650), r.millis("sweepIntervalMs", 1000, 24 * hour)),
      AdministratorsConfig(a.boolean("othersDirect")), indexing, retrieval)
  }
}
