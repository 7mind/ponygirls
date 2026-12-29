package chronicle

import baboon.runtime.shared.{BaboonCodecContext, BaboonJsonCodec}
import chronicle.api.*
import io.circe.{Json, Decoder}
import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{Files, Path}
import java.util.UUID
import ponygirls.auth.{IndexingPolicy, Secrets}
import ponygirls.auth.boundary.{DeclaredIdentityConfig, IdentityConfig, ProviderConfig, RuleConfig, SignInConfig, SignInSettings}
import ponygirls.auth.sso.{SignInConfigFault, SignInConfigReason}
import ponygirls.retrieval.{EmbeddingManifest, HttpEmbeddingService, RetrievalError}
import ponygirls.runtime.{BoundedSecretFile, DatabaseWait, JdbcConfig, JdbcLimits, JdbcPoolSizing}
import ponygirls.storage.Store
import scala.concurrent.duration.*

case class DomainError(code: String, detail: String) extends RuntimeException(code)
object Check {
  def apply(ok: Boolean, code: String, detail: String): Unit = if (!ok) throw DomainError(code, detail)
  def page(offset: Int, limit: Int): Unit = apply(offset >= 0 && offset <= 100000 && limit >= 1 && limit <= 100, "invalid", "invalid page bounds")
  val maximumContentPageSize = 100
  def contentPage(offset: Int,limit: Int): Unit = apply(offset >= 0 && limit >= 1 && limit <= maximumContentPageSize,"invalid","invalid content page bounds")
  def text(s: String, max: Int): Unit = apply(s.nonEmpty && s.length <= max, "invalid", "invalid text length")
}
object Wire {
  val ctx = BaboonCodecContext.Default
  val versions = VersionInfo(ClientEnvelope.baboonDomainVersion, ClientEnvelope.baboonDomainVersion, List(ClientEnvelope.baboonDomainVersion))
  def negotiate(offered: List[String]): String = versions.supported.find(offered.contains).getOrElse(throw DomainError("version-mismatch","unsupported API version"))
  def encode[A](codec: BaboonJsonCodec[A], value: A): Json = codec.encode(ctx, value)
  def decode[A](codec: BaboonJsonCodec[A], json: Json): A = codec.decode(ctx, json).fold(_ => throw DomainError("invalid", "invalid payload"), identity)
  def parse(s: String): Json = io.circe.parser.parse(s).fold(_ => throw DomainError("invalid", "invalid JSON"), identity)
  def hash(s: String): String = Secrets.digest(s)
  def canonical(j: Json): String = j.deepDropNullValues.noSpacesSortKeys
  def secret(): String = Secrets.generate()
}
/** An identity of a provider that signs a configured user in (`users[].identities`): `scope` exactly for a provider
  * that has no one scope. */
final case class UserIdentityConfig(provider: String, scope: Option[String], subject: String)
final case class UserConfig(id: String, login: String, passwordHashFile: String, enabled: Boolean, admin: Boolean, identities: Vector[UserIdentityConfig])
object UserConfig {
  /** A user without identities of a provider: the construction of before them. */
  def apply(id: String, login: String, passwordHashFile: String, enabled: Boolean, admin: Boolean): UserConfig = UserConfig(id,login,passwordHashFile,enabled,admin,Vector.empty)
}
final case class SignupConfig(enabled: Boolean, requireApproval: Boolean, maxUsers: Int)
final case class EnrollmentConfig(enabled: Boolean, ttlSeconds: Int)
/** Imperative accounts (self-signup, admin enrollment). `enabled` is the master switch: it is never derived from the
  * creation flags, and turning it off suspends the accounts without revoking anything. `sso`: provider sign-in as
  * the file states it (the shared account library's block), judged by `SignInSettings`; absent: off. */
final case class AccountsConfig(enabled: Boolean, keyFile: Option[String], signup: SignupConfig, enrollment: EnrollmentConfig, issuer: Option[String], reservedUsernames: List[String], sso: Option[SignInConfig])
object AccountsConfig {
  /** Accounts without provider sign-in: the construction of before it. */
  def apply(enabled: Boolean, keyFile: Option[String], signup: SignupConfig, enrollment: EnrollmentConfig, issuer: Option[String], reservedUsernames: List[String]): AccountsConfig =
    AccountsConfig(enabled,keyFile,signup,enrollment,issuer,reservedUsernames,None)
  val service = "chronicle"
  val defaultRequireApproval = true
  val defaultMaxUsers = 100
  val defaultEnrollmentTtlSeconds = 86400
}
/** A fault of provider sign-in's configuration (`SignInSettings`) as this server reports it, where it reports a fault
  * of its `accounts` block: `config`, with the member as the file spells it and why. Never a value: what a fault knows
  * of the configuration beside the member (the names it would have taken) is not printed. */
object SignInFault {
  def refusal(fault: SignInConfigFault): DomainError = {
    val member=if(fault.member=="sso" || fault.member.startsWith("sso.")) "accounts."+fault.member else fault.member
    val why=fault.reason match {
      case SignInConfigReason.Required => "is required"
      case SignInConfigReason.Forbidden => "is not allowed here"
      case SignInConfigReason.Malformed => "is malformed"
      case SignInConfigReason.OutOfRange => "is out of range"
      case SignInConfigReason.Duplicate => "is given twice"
      case SignInConfigReason.Unreadable => "cannot be read"
      case SignInConfigReason.NotAssertable => "is not something its provider asserts"
      case SignInConfigReason.Unknown(_) => "is unknown"
    }
    DomainError("config",s"$member $why")
  }
}
object TokenPolicy { val maximumPerOwner = 100 }
/** The rule of a declared directory, for the users of a configuration and of a declaration, each as its id and its
  * login: ids distinct and logins distinct; an id of 1 to 128 characters without U+0000; a login of 1 to 128 characters,
  * none of them a control character. It is the rule of the shared account library for the directory it is given
  * (ponygirls.auth, `Accounts.directory`; the password hash is judged where the hash file is read, DeclaredUsers.load),
  * stated here once so that the same users are refused wherever they are declared: a configuration when it is loaded
  * (Config.validate) and a declaration at a start, before the start writes a user, on every store (PostgresLifecycle,
  * and the in-memory store of the contracts). A refusal is `config` and names the rule, never a value. An empty id is
  * refused: before the browser sessions moved to the shared account tables it was admitted (owner decisions P6c and
  * P6d of docs/drafts/20261201-1843-chronicle-accounts-on-shared-library.md, section 3, rows 24, 30 and 31). */
object DeclaredDirectoryRule {
  val maximumLength = 128
  def apply(users: List[(String,String)]): Unit = {
    Check(users.map(_._1).distinct.size==users.size && users.map(_._2).distinct.size==users.size,"config","duplicate users")
    Check(users.forall { (id,login) =>
      id.nonEmpty && id.length<=maximumLength && !id.contains('\u0000') && login.nonEmpty && login.length<=maximumLength && !login.exists(_.isControl)
    },"config",s"invalid user: an id is 1 to $maximumLength characters without U+0000, a login 1 to $maximumLength characters without control characters")
  }
}
/** `operateJobs`: the account-plane scope OperateJobs (JobOperations), given only by naming it in `scopes`. */
final case class StaticTokenConfig(id: UUID, userId: String, name: String, scopes: List[Scope], tokenFile: String, operateJobs: Boolean = false)
enum AnnotationProtocol(val key: String) {
  case OpenAI extends AnnotationProtocol("openai")
  case BlockTagger extends AnnotationProtocol("block-tagger")
}
object AnnotationProtocol {
  def parse(raw: String): Either[String, AnnotationProtocol] = raw match {
    case "openai"       => Right(OpenAI)
    case "block-tagger" => Right(BlockTagger)
    case _              => Left(s"unknown annotation protocol: $raw")
  }
}
final case class ModelConfig(endpoint: String, model: String, revision: String, credentialFile: String, timeoutSeconds: Int, maxResponseBytes: Int, requestPolicy: AnnotationRequestPolicy, protocol: AnnotationProtocol = AnnotationProtocol.OpenAI, transitionMargin: Double = 1.0, servingModel: Option[String] = None, servingRevision: Option[String] = None, servingPolicy: Option[String] = None) {
  def effectiveModel: String = servingModel.getOrElse(model)
  def effectiveRevision: String = servingRevision.getOrElse(revision)
  def effectivePolicy: String = servingPolicy.getOrElse(requestPolicy.identity)
  def hasDistinctProfileIdentity: Boolean = servingModel.isDefined || servingRevision.isDefined || servingPolicy.isDefined
}
final case class EmbeddingConfig(endpoint: String, model: String, revision: String, credentialFile: String, timeoutSeconds: Int, maxResponseBytes: Int, dimensions: Int, queryPrefix: String, documentPrefix: String, sendDimensions: Boolean)
/** How the embedding operation is reached: what an `embedding` block states whichever way it states the identity. */
final case class EmbeddingAccess(endpoint: String, credentialFile: String, timeoutSeconds: Int, maxResponseBytes: Int) {
  /** The block of a resolved configuration: this access with the identity of `space`. */
  def identified(space: EmbeddingSpaceDescriptor): EmbeddingConfig =
    EmbeddingConfig(endpoint,space.model,space.revision,credentialFile,timeoutSeconds,maxResponseBytes,space.dimensions,space.queryPrefix,space.documentPrefix,space.sendDimensions)
}
/** The `embedding` block of a configuration file, as it is read. A block states the identity of what it embeds with
  * in one of two ways, and one never stands in for the other:
  *  - '''declared''': the block states the embedding space itself, by the six keys `model`, `revision`, `dimensions`,
  *    `sendDimensions`, `queryPrefix` and `documentPrefix` (`sendDimensions` omitted is false). It is an
  *    [[EmbeddingConfig]];
  *  - '''reported''': the block names where its embedding service publishes its manifest, `manifestUrl`, and none of
  *    the six. What the identity is, a start learns from the service and from what it adopted last
  *    ([[EmbeddingIdentity]]): a reported block has no identity member, so nothing reads one before that.
  * Both state `endpoint`, `credentialFile`, `timeoutSeconds` and `maxResponseBytes`. A block with `manifestUrl` and
  * any of the six, and a block with neither, is no block: refused where the configuration is read, `config`, with a
  * message that names the keys and no value. */
enum EmbeddingBlock {
  case Declared(embedding: EmbeddingConfig)
  case Reported(reached: EmbeddingAccess,manifestUrl: String)
  def access: EmbeddingAccess = this match {
    case Declared(embedding) => EmbeddingAccess(embedding.endpoint,embedding.credentialFile,embedding.timeoutSeconds,embedding.maxResponseBytes)
    case Reported(reached,_) => reached
  }
}
object EmbeddingBlock {
  /** The keys by which a block declares its identity, and the key by which it names a reported one. */
  val identityKeys: List[String] = List("model","revision","dimensions","sendDimensions","queryPrefix","documentPrefix")
  val reportedKey = "manifestUrl"
  /** The refusals of a block that states its identity twice, or not at all (they name keys, never a value). */
  val both = "embedding.manifestUrl excludes embedding.model, revision, dimensions, sendDimensions, queryPrefix and documentPrefix: an embedding identity is reported or declared, not both"
  val neither = "embedding states no identity: it needs manifestUrl, or model, revision, dimensions, queryPrefix and documentPrefix"
  /** The refusal of a reported block by a reader that resolves nothing ([[Config.load]], the decoder of [[Config]]). */
  val unresolved = "embedding.manifestUrl is resolved by a start of the server: this reader takes a declared embedding identity only"
  /** Decoding failures whose message names the keys, reported as they are where a configuration is read. */
  val namedFailures: Set[String] = Set(both,neither,unresolved)
  /** The refusals of a declared identity outside a manifest's bounds ([[bounded]]): each names its bound. */
  val nameBound = s"embedding.model and embedding.revision must be 1..${EmbeddingManifest.MaxNameLength} characters"
  val prefixBound = s"embedding.queryPrefix and embedding.documentPrefix must be at most ${EmbeddingManifest.MaxPrefixLength} characters"
  val textBound = s"embedding.model, revision, queryPrefix and documentPrefix must be Unicode text without a character of U+007F to U+009F, and their manifest at most ${EmbeddingManifest.MaxBytes} bytes"
  /** The refusal of an identity that Chronicle's catalogue cannot store ([[catalogued]]). */
  val storedBound = "the embedding identity's model, revision, queryPrefix and documentPrefix must not hold U+0000: Chronicle's catalogue of embedding spaces cannot store that character"
  /** The start registers the identity's space in the catalogue of embedding spaces as `jsonb` (IndexProfiles), which
    * has no U+0000: an identity one of whose four texts holds it is refused, `config`, declared in a file or reported
    * by a manifest alike (a manifest may hold the character; the ledger of adopted manifests stores it). */
  def catalogued(embedding: EmbeddingConfig): Unit =
    Check(!List(embedding.model,embedding.revision,embedding.queryPrefix,embedding.documentPrefix).exists(_.contains('\u0000')),"config",storedBound)
  /** A declared identity is recorded in the ledger of adopted manifests as a manifest without details
    * ([[EmbeddingLedger]]), so it is within a manifest's bounds (`EmbeddingManifest.validate`): `config` otherwise,
    * with a message that names the bound and no value. A resolved identity is a manifest's, and so within them. */
  def bounded(embedding: EmbeddingConfig): Unit = {
    Check(List(embedding.model,embedding.revision).forall(text => text.nonEmpty && text.length<=EmbeddingManifest.MaxNameLength),"config",nameBound)
    Check(List(embedding.queryPrefix,embedding.documentPrefix).forall(_.length<=EmbeddingManifest.MaxPrefixLength),"config",prefixBound)
    // Everything else a manifest refuses, by the manifest's own check: no rule of it is restated here.
    try EmbeddingManifest(EmbeddingSpaceDescriptor.from(embedding),None).validate() catch { case _: RetrievalError => throw DomainError("config",textBound) }
  }
}
/** A configuration as its file states it, before a start resolved its embedding identity. `embedding` is the block as
  * read. What the stages of a start before the resolution read is here by name: the listen address, and how the
  * database is reached and waited for. Everything else is reached through `resolved` alone, as the [[Config]] the
  * server is built from. It has no [[EmbeddingConfig]] and no profile, so a reported identity cannot be read as an
  * identity before it is resolved.
  *
  * Where it is read ([[ConfigFile.parse]]) a file with a declared block is validated whole, as [[Config.validate]]
  * does; a file with a reported block has everything validated but the identity ([[Config.validateSettings]]), which
  * does not exist yet, and then what the embedding service would refuse of the block when it is acquired
  * (`HttpEmbeddingService.check`: a transport outside its bounds, a manifest URL that is no full HTTP URL or is not
  * of the embedding operation's origin), `config`, so that such a block is refused in the stage that reads the file. */
final class ConfigFile private (val storage: Store.AxisChoiceDef,val search: SearchDoor.Settings,val embedding: EmbeddingBlock,settings: EmbeddingConfig => Config,val listenHost: String,val listenPort: Int,jdbc: Option[JdbcConfig],val databaseLimits: JdbcLimits,val databaseStartWait: FiniteDuration,val nativeStore: Option[NativeStoreSettings]) {
  def jdbcConfig: JdbcConfig = jdbc.getOrElse(throw DomainError("config","JDBC is not available for this storage choice"))
  /** The configuration under `manifest`: this file's settings, and an `embedding` whose identity members are those of
    * the manifest's space. It is validated whole ([[Config.validate]]): every check that is made of a declared
    * identity where its file is read is made of a reported one here, by the same code and with the same failure,
    * before anything is built from it. For a declared block `manifest` is the block's own (the manifest of its space,
    * without details), and the result is what the block states. */
  def resolved(manifest: EmbeddingManifest): Config = {
    val config=settings(embedding.access.identified(manifest.space))
    config.validate()
    config
  }
}
object ConfigFile {
  /** No identity: what stands in the place of one while the settings of a file with a reported block are validated
    * ([[Config.validateSettings]], which reads no member of it). Every check of an identity refuses it, and the
    * configuration that holds it does not leave [[parse]]. */
  private val unidentified: EmbeddingSpaceDescriptor = ponygirls.retrieval.EmbeddingSpace("","",0,false,"","","")
  /** The configuration `json` states: `config` with `invalid configuration` for a decoding failure, except one whose
    * message names its keys (never a value), and the failure of the validation otherwise. */
  def parse(json: Json): ConfigFile = parseWith(json,StorageSelection.read)

  private[chronicle] def parseWith(json: Json,admit: io.circe.HCursor => Decoder.Result[Store.AxisChoiceDef]): ConfigFile = {
    val stated=json.as(using Config.statedWith(admit)).fold(failure => throw Config.unreadable(failure),identity)
    val checked=stated.block match {
      case EmbeddingBlock.Declared(embedding) => val config=stated.settings(embedding); config.validate(); config
      case EmbeddingBlock.Reported(reached,manifestUrl) =>
        val config=stated.settings(reached.identified(unidentified)); config.validateSettings()
        try HttpEmbeddingService.check(EmbeddingIdentity.transport(reached),manifestUrl) catch { case error: RetrievalError => throw DomainError(error.code,error.detail) }
        config
    }
    new ConfigFile(stated.storage,checked.search,stated.block,stated.settings,checked.listenHost,checked.listenPort,Option.when(checked.nativeStore.isEmpty)(checked.jdbcConfig),checked.databaseLimits,checked.databaseStartWait,checked.nativeStore)
  }
  /** The server's configuration file ([[parse]]). */
  def read(path: String): ConfigFile = parse(Wire.parse(Files.readString(Path.of(path))))
}
/** `incrementalPublication`: an append to an indexed session publishes only its tail as the next version of the published
  * generation's lineage (ingest-limits spec §5.6); false: every publication is a full one (a root). `metadataHorizonWindows`:
  * the metadata horizon of both kinds of publication (ProblemRows.metadataHorizonWindows; the default gives every piece its
  * passage's final metadata). A lineage continues only under the horizon it was published with: a changed horizon makes
  * each session's next publication a root. Neither is part of the index profile. `publicationStatementTimeout`: the statement
  * timeout of a publication's staging transactions (restart-robustness spec §4), `publicationTimeout`.
  * `annotationContinuations` (ANNOT2, read at start): an annotation answer that stops at a fragment boundary keeps its parts
  * and the rest of the window is asked; off, it is rejected `annotation-partition-incomplete` and the whole window asked
  * again. Not part of the index profile. `claimOrder` (read at start; indexing-claim-order spec §6): `SourceId` is today's
  * order, `Waiting` the waiting order of ClaimOrder with `bulkLanes` bulk-preferring lanes (ignored under `SourceId`).
  * `largeLanes` (read at start): the lanes that run large jobs (LargeJobs), and so the large jobs that
  * run at once in this process: under `Waiting` the first `largeLanes` lanes (ClaimLane.of), each owning one large-job
  * permit; under `SourceId` the permits that iterations hold at once (ModelAdmission). Not part of the index profile.
  * `providerBackoff` (read at start; provider back-off, design note 20261126-1845, owner's decisions Q177/Q178): a classified
  * model-provider failure holds its job (ProviderBackoff) and pauses the lane that ran it; off, every provider failure is
  * recorded as before. `embeddingSessions`: dedicated embedding and publication workers. Zero retains the combined
  * worker for deployments that have not opted into separate scheduling. Neither changes the index profile. */
final case class IndexingCapacity(annotationSessions: Int,embeddingRequests: Int,embeddingBatchSize: Int,incrementalPublication: Boolean=true,metadataHorizonWindows: Int=ProblemRows.metadataHorizonWindows,publicationStatementTimeout: Option[FiniteDuration]=None,annotationContinuations: Boolean=false,claimOrder: ClaimOrderSetting=ClaimOrderSetting.SourceId,bulkLanes: Int=1,providerBackoff: Boolean=false,largeLanes: Int=1,embeddingSessions: Int=0) {
  def validate(): Unit = {
    Check(annotationSessions>=1 && annotationSessions<=8,"config","annotation session capacity must be 1..8")
    Check(embeddingSessions>=0 && embeddingSessions<=8,"config","indexing.embeddingSessions must be 0..8")
    Check(embeddingRequests>=1 && embeddingRequests<=32,"config","embedding request capacity must be 1..32")
    Check(embeddingBatchSize>=1 && embeddingBatchSize<=16,"config","embedding batch size must be 1..16")
    Check(bulkLanes>=1,"config","indexing.bulkLanes must be at least 1")
    Check(largeLanes>=1,"config","indexing.largeLanes must be at least 1")
    // The first `largeLanes` lanes run large jobs, `bulkLanes` lanes prefer bulk work and at least one prefers fresh work
    // (spec R5). The large lanes are compared with what the checks before leave of the sessions (1 to 6), not added to the
    // bulk lanes: a sum of two given numbers can be no Int.
    if(claimOrder==ClaimOrderSetting.Waiting) {
      Check(annotationSessions>=3,"config","indexing.claimOrder \"waiting\" needs indexing.annotationSessions of at least 3")
      Check(bulkLanes<=annotationSessions-2,"config","indexing.bulkLanes must be 1..annotationSessions-2 with indexing.claimOrder \"waiting\"")
      Check(largeLanes<=annotationSessions-bulkLanes-1,"config","indexing.largeLanes must be 1..annotationSessions-bulkLanes-1 with indexing.claimOrder \"waiting\"")
    }
    // Under today's order a large-job permit is held by an iteration of any lane: no more permits than lanes.
    else Check(largeLanes<=annotationSessions,"config","indexing.largeLanes must be 1..annotationSessions with indexing.claimOrder \"source-id\"")
  }
  /** The publication keys, checked at start (Config.validate). */
  def validatePublication(limits: JdbcLimits): Unit = {
    Check(metadataHorizonWindows>=1,"config","indexing.metadataHorizonWindows must be 1..2147483647")
    Check(publicationStatementTimeout.forall(value => value>=limits.statementTimeout && value<=IndexingCapacity.maximumPublicationStatementTimeout),"config","indexing.publicationStatementTimeoutMs must be databaseLimits.statementTimeoutMs..3600000")
  }
  /** The configured publication statement timeout; omitted, the default, or the configured statement timeout where that
    * is longer (a configuration valid before the key stays valid). */
  def publicationTimeout(limits: JdbcLimits): FiniteDuration =
    publicationStatementTimeout.getOrElse(IndexingCapacity.publicationStatementTimeout.max(limits.statementTimeout))
}
object IndexingCapacity {
  val defaults = IndexingCapacity(4,8,16)
  /** The start failure of a present `indexing.annotationContinuations` that is not a boolean (names the key, not the value). */
  val continuationsInvalid = "indexing.annotationContinuations must be true or false"
  /** The start failures of a present `indexing.claimOrder` / `indexing.bulkLanes` of the wrong kind (name the key only). */
  val claimOrderInvalid = "indexing.claimOrder must be \"source-id\" or \"waiting\""
  val bulkLanesInvalid = "indexing.bulkLanes must be an integer"
  /** The start failure of a present `indexing.largeLanes` that is not an integer (names the key, not the value). */
  val largeLanesInvalid = "indexing.largeLanes must be an integer"
  /** The start failure of a present `indexing.providerBackoff` that is not a boolean (names the key, not the value). */
  val providerBackoffInvalid = "indexing.providerBackoff must be true or false"
  /** Decoding failures whose message names the key, reported as they are by Config.load. */
  val namedFailures: Set[String] = Set(continuationsInvalid,claimOrderInvalid,bulkLanesInvalid,providerBackoffInvalid,largeLanesInvalid)
  /** A publication's statements (P1-P3) run up to this long: after a database restart the vector index is read from disk. */
  val publicationStatementTimeout: FiniteDuration = 5.minutes
  val maximumPublicationStatementTimeout: FiniteDuration = 1.hour
}
final case class Config(listenHost: String, listenPort: Int, allowedOrigin: String, secureCookies: Boolean, jdbcUrl: String, databaseUser: String, databasePasswordFile: String, users: List[UserConfig], maxBodyBytes: Int, maxFiles: Int, maxFileBytes: Long, maxMessages: Int, sessionTtlSeconds: Int, annotation: ModelConfig, embedding: EmbeddingConfig, allowInsecureHttp: Boolean, staticTokens: List[StaticTokenConfig],indexing: IndexingCapacity,databaseLimits: JdbcLimits,accounts: Option[AccountsConfig],maxRawReadBytes: Long,maxIndexingBudgetBytes: Long,maxSmallJobBudgetBytes: Option[Long],maxRecordBytes: Long,databaseStartWaitMs: Long,databaseRequestConnections: Option[Int],databaseBackgroundConnections: Option[Int],indexingPolicy: IndexingPolicy,search: SearchDoor.Settings,nativeStore: Option[NativeStoreSettings]) {
  def accountsEnabled: Boolean = accounts.exists(_.enabled)
  /** The identities that the file assigns to its users, as the loader of provider sign-in takes them: each user's in
    * the order of its list. */
  def declaredIdentities: Vector[DeclaredIdentityConfig] =
    users.toVector.flatMap(user => user.identities.map(identity => DeclaredIdentityConfig(user.id,identity.provider,IdentityConfig(identity.scope,identity.subject))))
  /** The browser session cookie's name, the only one read and written. With `secureCookies` (an `https:` origin) it has the
    * `__Host-` prefix, which browsers accept only from this exact host over HTTPS with `Secure`, `Path=/` and no `Domain`, so
    * no other origin of the site and no plain-HTTP response can plant it; the plain-HTTP modes cannot carry the prefix. */
  def sessionCookieName: String = if(secureCookies) Config.secureSessionCookieName else Config.plainSessionCookieName
  def jdbcConfig: JdbcConfig = {
    Check(nativeStore.isEmpty,"config","JDBC is not available for this storage choice")
    JdbcConfig(jdbcUrl,databaseUser,Path.of(databasePasswordFile),databaseLimits)
  }
  def databaseStartWait: FiniteDuration = databaseStartWaitMs.millis
  /** The pool (restart-robustness spec §5) from `databaseLimits.requestConnections` and `backgroundConnections`. */
  def databasePool: JdbcPoolSizing =
    JdbcPoolSizing.partitioned(databaseLimits,databaseRequestConnections,databaseBackgroundConnections,Config.minimumBackgroundConnections)
      .fold(invalid => throw DomainError("config",s"databaseLimits.$invalid"),identity)
  def profile: String = IndexProfileCatalog.current(this).preferred.profile
  def validate(): Unit = { validateSettings(); validateIdentity() }
  /** The checks of the embedding identity, declared in the file or resolved by a start: the dimensions the index takes,
    * the bounds of an embedding manifest ([[EmbeddingBlock.bounded]]) and what the catalogue of embedding spaces
    * stores ([[EmbeddingBlock.catalogued]]). */
  private[chronicle] def validateIdentity(): Unit = { SearchPolicy.dimensions(this); EmbeddingBlock.bounded(embedding); EmbeddingBlock.catalogued(embedding) }
  /** Everything `validate` checks but the embedding identity. It reads no identity member of `embedding` (model,
    * revision, dimensions, `sendDimensions`, the prefixes), so the settings of a file whose identity is reported are
    * checked by it where the file is read, before an identity exists ([[ConfigFile.parse]]). */
  private[chronicle] def validateSettings(): Unit = {
    indexing.validate()
    indexing.validatePublication(databaseLimits)
    if(nativeStore.isEmpty) {
      try jdbcConfig.validate() catch { case _: IllegalArgumentException => throw DomainError("config","invalid database configuration") }
      Check(DatabaseWait.startWait(databaseStartWaitMs).nonEmpty,"config",s"databaseLimits.startWaitMs must be ${DatabaseWait.minimumBound.toMillis}..${DatabaseWait.maximumBound.toMillis}")
      databasePool
    }
    DeclaredDirectoryRule(users.map(user => user.id -> user.login))
    accounts.foreach { a =>
      Check(a.enabled || !(a.signup.enabled || a.enrollment.enabled),"config","accounts.signup and accounts.enrollment require accounts.enabled")
      Check(a.enabled || a.sso.isEmpty,"config","accounts.sso requires accounts.enabled")
      if(a.enabled) {
        Check(a.keyFile.map(Path.of(_)).exists(path => path.isAbsolute && !path.normalize().startsWith(Path.of("/nix/store"))),"config","accounts require a runtime key file")
        Check(users.exists(u => u.enabled && u.admin),"config","accounts require an enabled administrator")
      }
    }
    // What provider sign-in's block states that needs neither a file nor a provider; the rest is judged where the
    // accounts' key file is read (ImperativeAccess.load).
    SignInSettings.checked(accounts.flatMap(_.sso),declaredIdentities).left.foreach(fault => throw SignInFault.refusal(fault))
    Check(staticTokens.map(_.id).distinct.size==staticTokens.size,"config","duplicate static token IDs")
    Check(staticTokens.groupBy(_.userId).values.forall(_.size<=TokenPolicy.maximumPerOwner),"config","static token owner limit")
    staticTokens.foreach { t =>
      Check(users.exists(_.id==t.userId),"config","static token owner must be configured")
      Check(t.name.nonEmpty && t.name.length<=128,"config","invalid static token name")
      Check(t.scopes.nonEmpty && t.scopes.distinct.size==t.scopes.size && (!t.scopes.contains(Scope.Raw)||t.scopes.contains(Scope.Read)) && (!t.operateJobs||t.scopes.contains(Scope.Read)),"config","invalid static token scopes")
      val path=Path.of(t.tokenFile)
      Check(path.isAbsolute && !path.normalize().startsWith(Path.of("/nix/store")),"config","static token requires runtime credential file")
    }
    Check(maxBodyBytes > 0 && maxBodyBytes <= Config.maximumBodyBytes && maxFileBytes > 0 && maxFiles > 0 && maxMessages > 0, "config", "invalid limits")
    Check(maxRawReadBytes > 0 && maxRawReadBytes <= Config.maximumRawReadBytes && maxIndexingBudgetBytes > 0 && maxSmallJobBudgetBytes.forall(_ > 0), "config", "invalid raw read or indexing budget limits")
    Check(maxRecordBytes >= Config.minimumRecordBytes && maxRecordBytes <= Config.maximumRecordBytes, "config", "maxRecordBytes must be 1048576..134217728")
    Check(sessionTtlSeconds > 0 && annotation.timeoutSeconds > 0 && embedding.timeoutSeconds > 0 && annotation.maxResponseBytes > 0 && embedding.maxResponseBytes > 0, "config", "invalid timeouts")
    val origin = java.net.URI.create(allowedOrigin)
    val loopbacks = Set("127.0.0.1","localhost","::1","[::1]")
    Check(origin.getHost != null && origin.getPort >= -1 && origin.getPort <= 65535, "config", "Origin must have a valid host and port")
    Check(origin.getRawPath.isEmpty && origin.getRawQuery==null && origin.getRawFragment==null && origin.getRawUserInfo==null, "config", "Origin must be scheme and authority only")
    Check((secureCookies && origin.getScheme=="https") || (!secureCookies && origin.getScheme=="http" && (allowInsecureHttp || (loopbacks.contains(listenHost) && loopbacks.contains(origin.getHost)))), "config", "HTTP requires insecure cookies and explicit allowInsecureHttp or loopback development")
  }
}
object Config {
  /** Compatibility constructor for legacy callers. The file decoder uses the primary constructor with an explicit selection. */
  def apply(
      listenHost: String, listenPort: Int, allowedOrigin: String, secureCookies: Boolean, jdbcUrl: String,
      databaseUser: String, databasePasswordFile: String, users: List[UserConfig], maxBodyBytes: Int, maxFiles: Int,
      maxFileBytes: Long, maxMessages: Int, sessionTtlSeconds: Int, annotation: ModelConfig, embedding: EmbeddingConfig,
      allowInsecureHttp: Boolean, staticTokens: List[StaticTokenConfig], indexing: IndexingCapacity, databaseLimits: JdbcLimits, accounts: Option[AccountsConfig],
      maxRawReadBytes: Long, maxIndexingBudgetBytes: Long, maxSmallJobBudgetBytes: Option[Long], maxRecordBytes: Long=Config.defaultMaxRecordBytes, databaseStartWaitMs: Long=DatabaseWait.defaultBound.toMillis,
      databaseRequestConnections: Option[Int]=None, databaseBackgroundConnections: Option[Int]=None, indexingPolicy: IndexingPolicy=IndexingPolicy.defaults, search: SearchDoor.Settings=SearchDoor.LegacyIndex): Config =
    new Config(listenHost,listenPort,allowedOrigin,secureCookies,jdbcUrl,databaseUser,databasePasswordFile,users,maxBodyBytes,maxFiles,maxFileBytes,maxMessages,
      sessionTtlSeconds,annotation,embedding,allowInsecureHttp,staticTokens,indexing,databaseLimits,accounts,maxRawReadBytes,maxIndexingBudgetBytes,maxSmallJobBudgetBytes,
      maxRecordBytes,databaseStartWaitMs,databaseRequestConnections,databaseBackgroundConnections,indexingPolicy,search,nativeStore=None)

  val maximumBodyBytes = 512*1024*1024
  /** GetRaw builds the raw in one database value and doubles it in its JSON response; PostgreSQL cannot build 1 GiB. */
  val maximumRawReadBytes: Long = 512L*1024*1024
  /** The estimated heap of one window of an indexing job and of one message's decode (IndexingBudget, ingest-limits spec
    * §5.2.7); no job is refused for its whole size. */
  val defaultIndexingBudgetBytes: Long = Int.MaxValue.toLong
  /** Part uploads: the largest raw record (one JSONL line); a record whose part exceeds the ordinary part bound travels
    * alone in a large part. The maximum keeps a message text derived from one record far below PostgreSQL's jsonb
    * string limit (256 MiB). */
  val defaultMaxRecordBytes: Long = 32L*1024*1024
  val secureSessionCookieName: String = "__Host-chronicle"
  val plainSessionCookieName: String = "chronicle_session"
  val minimumRecordBytes: Long = 1024L*1024
  val maximumRecordBytes: Long = 128L*1024*1024
  /** Background connections of a partitioned pool kept for short indexing work whatever long work holds. */
  val controlReserve = 2
  /** The publication gate's one permit and the [[controlReserve]]. */
  val minimumBackgroundConnections: Int = 1+controlReserve
  // An omitted member is absent; an explicit null is rejected, as for the other optional members.
  private def present[A: Decoder](cursor: io.circe.HCursor,field: String): Decoder.Result[Option[A]] =
    if(cursor.downField(field).focus.isEmpty) Right(None) else cursor.get[A](field).map(Some(_))
  private def optional[A: Decoder](cursor: io.circe.HCursor,field: String,omitted: A): Decoder.Result[A] = present[A](cursor,field).map(_.getOrElse(omitted))
  private val omittedAdmin = false
  given Decoder[UserIdentityConfig] = Decoder.instance { cursor => for {
    provider <- cursor.get[String]("provider")
    scope <- present[String](cursor,"scope")
    subject <- cursor.get[String]("subject")
  } yield UserIdentityConfig(provider,scope,subject) }
  // Provider sign-in (`accounts.sso`). A provider states its five members; the block's own and a rule's subject are
  // optional, with the standard values of the loader. A value of `asserted` is one text or a list of texts.
  private given Decoder[IdentityConfig] = Decoder.instance { cursor => for {
    scope <- present[String](cursor,"scope")
    subject <- cursor.get[String]("subject")
  } yield IdentityConfig(scope,subject) }
  private given Decoder[ProviderConfig] = Decoder.instance { cursor => for {
    name <- cursor.get[String]("name")
    kind <- cursor.get[String]("kind")
    enabled <- cursor.get[Boolean]("enabled")
    label <- cursor.get[String]("label")
    settings <- cursor.get[Json]("settings")
  } yield ProviderConfig(name,kind,enabled,label,settings) }
  private val assertedValues: Decoder[Vector[String]] = Decoder[String].map(Vector(_)).or(Decoder[Vector[String]])
  private given Decoder[RuleConfig] = Decoder.instance { cursor => for {
    name <- cursor.get[String]("name")
    provider <- cursor.get[String]("provider")
    everyone <- optional(cursor,"everyone",false)
    attributes <- optional(cursor,"asserted",io.circe.JsonObject.empty)
    asserted <- attributes.toVector.foldLeft[Decoder.Result[Vector[(String,Vector[String])]]](Right(Vector.empty)) { case (read,(attribute,values)) =>
      for { earlier <- read; texts <- values.as(using assertedValues) } yield earlier :+ (attribute -> texts)
    }
    identity <- present[IdentityConfig](cursor,"identity")
    outcome <- cursor.get[String]("outcome")
  } yield RuleConfig(name,provider,everyone,asserted,identity,outcome) }
  private given Decoder[SignInConfig] = Decoder.instance { cursor => for {
    origin <- present[String](cursor,"origin")
    sessionDays <- optional(cursor,"sessionDays",SignInConfig.StandardSessionDays)
    otherwise <- optional(cursor,"otherwise",SignInConfig.StandardOtherwise)
    passwordForm <- optional(cursor,"passwordForm",SignInConfig.StandardPasswordForm)
    providers <- optional(cursor,"providers",Vector.empty[ProviderConfig])
    rules <- optional(cursor,"rules",Vector.empty[RuleConfig])
  } yield SignInConfig(origin,sessionDays,otherwise,passwordForm,providers,rules) }
  given Decoder[UserConfig] = Decoder.instance { cursor => for {
    id <- cursor.get[String]("id")
    login <- cursor.get[String]("login")
    passwordHashFile <- cursor.get[String]("passwordHashFile")
    enabled <- cursor.get[Boolean]("enabled")
    admin <- optional(cursor,"admin",omittedAdmin)
    identities <- optional(cursor,"identities",Vector.empty[UserIdentityConfig])
  } yield UserConfig(id,login,passwordHashFile,enabled,admin,identities) }
  private val omittedCreation = false
  given Decoder[SignupConfig] = Decoder.instance { cursor => for {
    enabled <- optional(cursor,"enabled",omittedCreation)
    requireApproval <- optional(cursor,"requireApproval",AccountsConfig.defaultRequireApproval)
    maxUsers <- optional(cursor,"maxUsers",AccountsConfig.defaultMaxUsers)
  } yield SignupConfig(enabled,requireApproval,maxUsers) }
  given Decoder[EnrollmentConfig] = Decoder.instance { cursor => for {
    enabled <- optional(cursor,"enabled",omittedCreation)
    ttlSeconds <- optional(cursor,"ttlSeconds",AccountsConfig.defaultEnrollmentTtlSeconds)
  } yield EnrollmentConfig(enabled,ttlSeconds) }
  // The master switch is a required member of a present `accounts` object; everything else defaults to off.
  given Decoder[AccountsConfig] = Decoder.instance { cursor => for {
    enabled <- cursor.get[Boolean]("enabled")
    keyFile <- present[String](cursor,"keyFile")
    signup <- optional(cursor,"signup",SignupConfig(omittedCreation,AccountsConfig.defaultRequireApproval,AccountsConfig.defaultMaxUsers))
    enrollment <- optional(cursor,"enrollment",EnrollmentConfig(omittedCreation,AccountsConfig.defaultEnrollmentTtlSeconds))
    issuer <- present[String](cursor,"issuer")
    reservedUsernames <- optional(cursor,"reservedUsernames",List.empty[String])
    sso <- present[SignInConfig](cursor,"sso")
  } yield AccountsConfig(enabled,keyFile,signup,enrollment,issuer,reservedUsernames,sso) }
  given Decoder[StaticTokenConfig] = Decoder.instance { cursor => for {
    id <- cursor.get[UUID]("id")
    owner <- cursor.get[String]("userId")
    name <- cursor.get[String]("name")
    scopes <- cursor.get[List[String]]("scopes").flatMap(xs => JobOperations.scopes(xs).toRight(io.circe.DecodingFailure("invalid static token scopes",cursor.history)))
    file <- cursor.get[String]("tokenFile")
  } yield StaticTokenConfig(id,owner,name,scopes._1,file,scopes._2) }
  given Decoder[AnnotationRequestPolicy] = Decoder.instance { cursor => for {
    identity <- cursor.get[String]("identity")
    responseTokens <- cursor.get[Int]("responseTokens")
    body <- cursor.get[Option[Json]]("body").map(_.getOrElse(Json.obj()))
  } yield (identity,responseTokens,body) }.emap((identity,responseTokens,body) => AnnotationRequestPolicy.validate(identity,responseTokens,body))
  given Decoder[ModelConfig] = Decoder.instance { cursor => for {
    endpoint <- cursor.get[String]("endpoint")
    model <- cursor.get[String]("model")
    revision <- cursor.get[String]("revision")
    credential <- cursor.get[String]("credentialFile")
    timeout <- cursor.get[Int]("timeoutSeconds")
    bound <- cursor.get[Int]("maxResponseBytes")
    policy <- cursor.get[AnnotationRequestPolicy]("requestPolicy")
    protocol <- cursor.get[Option[String]]("protocol").flatMap {
      case None      => Right(AnnotationProtocol.OpenAI)
      case Some(raw) => AnnotationProtocol.parse(raw).left.map(msg => io.circe.DecodingFailure(msg, cursor.history))
    }
    margin <- cursor.get[Option[Double]]("transitionMargin").flatMap {
      case None => Right(1.0)
      case Some(m) if m.isFinite && m >= 0.0 => Right(m)
      case Some(_) => Left(io.circe.DecodingFailure("annotation.transitionMargin must be finite and >= 0", cursor.history))
    }
    servingModel <- cursor.get[Option[String]]("servingModel")
    servingRevision <- cursor.get[Option[String]]("servingRevision")
    servingPolicy <- cursor.get[Option[String]]("servingPolicy")
  } yield ModelConfig(endpoint,model,revision,credential,timeout,bound,policy,protocol,margin,servingModel,servingRevision,servingPolicy) }
  private val omittedSendDimensions = false
  given Decoder[EmbeddingConfig] = Decoder.instance { cursor => for {
    endpoint <- cursor.get[String]("endpoint")
    model <- cursor.get[String]("model")
    revision <- cursor.get[String]("revision")
    credential <- cursor.get[String]("credentialFile")
    timeout <- cursor.get[Int]("timeoutSeconds")
    bound <- cursor.get[Int]("maxResponseBytes")
    dimensions <- cursor.get[Int]("dimensions")
    queryPrefix <- cursor.get[String]("queryPrefix")
    documentPrefix <- cursor.get[String]("documentPrefix")
    sendDimensions <- if(cursor.downField("sendDimensions").focus.isEmpty) Right(omittedSendDimensions) else cursor.get[Boolean]("sendDimensions")
  } yield EmbeddingConfig(endpoint,model,revision,credential,timeout,bound,dimensions,queryPrefix,documentPrefix,sendDimensions) }
  /** The block by the keys it has: `manifestUrl` alone of the identity's keys is a reported block, the declared keys
    * without it a declared one (decoded as before), both and neither a failure that names the keys. */
  given Decoder[EmbeddingBlock] = Decoder.instance { cursor =>
    def has(key: String): Boolean = cursor.downField(key).focus.nonEmpty
    def refused(message: String): Decoder.Result[EmbeddingBlock] = Left(io.circe.DecodingFailure(message,cursor.history))
    val declared=EmbeddingBlock.identityKeys.exists(has)
    if(!cursor.value.isObject) Left(io.circe.DecodingFailure("expected embedding object",cursor.history))
    else if(has(EmbeddingBlock.reportedKey) && declared) refused(EmbeddingBlock.both)
    else if(has(EmbeddingBlock.reportedKey)) for {
      endpoint <- cursor.get[String]("endpoint")
      credential <- cursor.get[String]("credentialFile")
      timeout <- cursor.get[Int]("timeoutSeconds")
      bound <- cursor.get[Int]("maxResponseBytes")
      manifestUrl <- cursor.get[String](EmbeddingBlock.reportedKey)
    } yield EmbeddingBlock.Reported(EmbeddingAccess(endpoint,credential,timeout,bound),manifestUrl)
    else if(declared) cursor.as[EmbeddingConfig].map(EmbeddingBlock.Declared(_))
    else refused(EmbeddingBlock.neither)
  }
  /** Every key of the section is optional: an omitted capacity takes its default (a section may set only the switch). */
  given Decoder[IndexingCapacity] = Decoder.instance { cursor =>
    def integer(field: String): Decoder.Result[Int] = cursor.downField(field).focus.flatMap(_.asNumber).flatMap(_.toInt)
      .toRight(io.circe.DecodingFailure("expected capacity integer",cursor.downField(field).history))
    def capacity(field: String,omitted: Int): Decoder.Result[Int] = if(cursor.downField(field).focus.isEmpty) Right(omitted) else integer(field)
    val continuations=cursor.downField("annotationContinuations")
    for {
      _ <- Either.cond(cursor.value.isObject,(),io.circe.DecodingFailure("expected indexing object",cursor.history))
      annotation <- capacity("annotationSessions",IndexingCapacity.defaults.annotationSessions)
      embeddingSessions <- capacity("embeddingSessions",IndexingCapacity.defaults.embeddingSessions)
      embedding <- capacity("embeddingRequests",IndexingCapacity.defaults.embeddingRequests)
      batch <- capacity("embeddingBatchSize",IndexingCapacity.defaults.embeddingBatchSize)
      incremental <- if(cursor.downField("incrementalPublication").focus.isEmpty) Right(true) else cursor.get[Boolean]("incrementalPublication")
      horizon <- if(cursor.downField("metadataHorizonWindows").focus.isEmpty) Right(ProblemRows.metadataHorizonWindows) else integer("metadataHorizonWindows")
      publication <- present[Long](cursor,"publicationStatementTimeoutMs")
      continued <- continuations.focus.fold(Right(IndexingCapacity.defaults.annotationContinuations))(_.asBoolean.toRight(io.circe.DecodingFailure(IndexingCapacity.continuationsInvalid,continuations.history)))
      order <- cursor.downField("claimOrder").focus.fold(Right(IndexingCapacity.defaults.claimOrder))(value => value.asString.flatMap(ClaimOrderSetting.parse)
        .toRight(io.circe.DecodingFailure(IndexingCapacity.claimOrderInvalid,cursor.downField("claimOrder").history)))
      bulk <- cursor.downField("bulkLanes").focus.fold(Right(IndexingCapacity.defaults.bulkLanes))(value => value.asNumber.flatMap(_.toInt)
        .toRight(io.circe.DecodingFailure(IndexingCapacity.bulkLanesInvalid,cursor.downField("bulkLanes").history)))
      backoff <- cursor.downField("providerBackoff").focus.fold(Right(IndexingCapacity.defaults.providerBackoff))(_.asBoolean
        .toRight(io.circe.DecodingFailure(IndexingCapacity.providerBackoffInvalid,cursor.downField("providerBackoff").history)))
      large <- cursor.downField("largeLanes").focus.fold(Right(IndexingCapacity.defaults.largeLanes))(value => value.asNumber.flatMap(_.toInt)
        .toRight(io.circe.DecodingFailure(IndexingCapacity.largeLanesInvalid,cursor.downField("largeLanes").history)))
    } yield IndexingCapacity(annotation,embedding,batch,incremental,horizon,publication.map(_.millis),continued,order,bulk,backoff,large,embeddingSessions)
  }
  given Decoder[JdbcLimits] = Decoder.instance { cursor => for {
    connections <- cursor.get[Int]("maxConnections")
    queued <- cursor.get[Int]("maxQueued")
    queue <- cursor.get[Long]("queueTimeoutMs")
    connect <- cursor.get[Long]("connectTimeoutMs")
    statement <- cursor.get[Long]("statementTimeoutMs")
    lock <- cursor.get[Long]("lockTimeoutMs")
    idle <- cursor.get[Long]("idleTransactionTimeoutMs")
    socket <- cursor.get[Long]("socketTimeoutMs")
  } yield JdbcLimits(connections,queued,queue.millis,connect.millis,statement.millis,lock.millis,idle.millis,socket.millis) }
  /** Optional beside the eight required limits: how long a start waits for the database to accept queries. */
  private val startWaitMs: Decoder[Long] = Decoder.instance(optional(_,"startWaitMs",DatabaseWait.defaultBound.toMillis))
  /** Optional beside the eight required limits: the pool's request and background connections. */
  private val poolKeys: Decoder[(Option[Int],Option[Int])] = Decoder.instance(cursor => for {
    request <- present[Int](cursor,"requestConnections")
    background <- present[Int](cursor,"backgroundConnections")
  } yield (request,background))
  private final case class DatabaseSettings(url: String,user: String,passwordFile: String,limits: JdbcLimits,
      waitMs: Long,request: Option[Int],background: Option[Int])
  private val databaseMembers=Set("jdbcUrl","databaseUser","databasePasswordFile","databaseLimits")
  // The legacy Config fields stay populated but no memory binding opens them. The inert statement limit is the
  // runtime's minimum, so omitting database settings adds no PostgreSQL-specific floor to publication settings.
  private val unusedDatabase=DatabaseSettings("jdbc:postgresql://localhost:1/unused","unused","/dev/null",
    JdbcLimits(1,0,1.second,1.second,1.millis,1.second,1.second,1.second),DatabaseWait.defaultBound.toMillis,None,None)
  private def database(cursor: io.circe.HCursor,storage: Store.AxisChoiceDef): Decoder.Result[DatabaseSettings] =
    if(storage==Store.Memory && databaseMembers.forall(key => cursor.downField(key).focus.isEmpty)) Right(unusedDatabase)
    else for {
      jdbcUrl <- cursor.get[String]("jdbcUrl")
      user <- cursor.get[String]("databaseUser")
      passwordFile <- cursor.get[String]("databasePasswordFile")
      limits <- cursor.get[JdbcLimits]("databaseLimits")
      waitMs <- cursor.downField("databaseLimits").as(using startWaitMs)
      pooled <- cursor.downField("databaseLimits").as(using poolKeys)
    } yield DatabaseSettings(jdbcUrl,user,passwordFile,limits,waitMs,pooled._1,pooled._2)
  /** What a file states: its `embedding` block as read, and the configuration it gives for an [[EmbeddingConfig]]
    * (the block's own for a declared block, a resolved one for a reported block: [[ConfigFile]]). */
  private[chronicle] final class Stated(val storage: Store.AxisChoiceDef,val block: EmbeddingBlock,val settings: EmbeddingConfig => Config)
  private[chronicle] val stated: Decoder[Stated] = statedWith(StorageSelection.read)
  private[chronicle] def statedWith(admit: io.circe.HCursor => Decoder.Result[Store.AxisChoiceDef]): Decoder[Stated] = Decoder.instance { cursor => for {
    storage <- admit(cursor)
    search <- SearchDoor.read(cursor,storage)
    native <- NativeStoreSettings.read(cursor,storage)
    listenHost <- cursor.get[String]("listenHost")
    listenPort <- cursor.get[Int]("listenPort")
    allowedOrigin <- cursor.get[String]("allowedOrigin")
    secureCookies <- cursor.get[Boolean]("secureCookies")
    db <- if(native.isDefined) Right(unusedDatabase) else database(cursor,storage)
    users <- cursor.get[List[UserConfig]]("users")
    staticTokens <- if(cursor.downField("staticTokens").focus.isEmpty) Right(Nil) else cursor.get[List[StaticTokenConfig]]("staticTokens")
    maxBodyBytes <- cursor.get[Int]("maxBodyBytes")
    maxFiles <- cursor.get[Int]("maxFiles")
    maxFileBytes <- cursor.get[Long]("maxFileBytes")
    maxMessages <- cursor.get[Int]("maxMessages")
    sessionTtlSeconds <- cursor.get[Int]("sessionTtlSeconds")
    annotation <- cursor.get[ModelConfig]("annotation")
    block <- cursor.get[EmbeddingBlock]("embedding")
    allowInsecureHttp <- if(cursor.downField("allowInsecureHttp").focus.isEmpty) Right(false) else cursor.get[Boolean]("allowInsecureHttp")
    indexing <- if(cursor.downField("indexing").focus.isEmpty) Right(IndexingCapacity.defaults) else cursor.get[IndexingCapacity]("indexing")
    indexingPolicy <- IndexingPolicy.decode(cursor)
    accounts <- present[AccountsConfig](cursor,"accounts")
    // Omitted: everything /api/ingest can store stays readable.
    maxRawReadBytes <- optional(cursor,"maxRawReadBytes",maxBodyBytes.toLong)
    maxIndexingBudgetBytes <- optional(cursor,"maxIndexingBudgetBytes",defaultIndexingBudgetBytes)
    // Retired (ingest-limits spec §5.2.7): accepted and validated so existing configurations start, without effect.
    maxSmallJobBudgetBytes <- present[Long](cursor,"maxSmallJobBudgetBytes")
    maxRecordBytes <- optional(cursor,"maxRecordBytes",defaultMaxRecordBytes)
  } yield new Stated(storage,block,embedding => new Config(listenHost,listenPort,allowedOrigin,secureCookies,db.url,db.user,db.passwordFile,users,maxBodyBytes,maxFiles,maxFileBytes,maxMessages,sessionTtlSeconds,annotation,embedding,allowInsecureHttp,staticTokens,indexing,db.limits,accounts,maxRawReadBytes,maxIndexingBudgetBytes,maxSmallJobBudgetBytes,maxRecordBytes,db.waitMs,db.request,db.background,indexingPolicy,search,nativeStore=native)) }
  private val postgresRequired = "this configuration reader requires storage: postgresql"
  /** Legacy tools use the JDBC settings from `Config` directly. Only the server's `ConfigFile` keeps the store
    * choice, and only a start resolves a reported embedding block ([[EmbeddingBlock.unresolved]]). */
  given Decoder[Config] = stated.emap { file =>
    if(file.storage!=Store.Postgres) Left(postgresRequired)
    else file.block match {
      case EmbeddingBlock.Declared(embedding) => Right(file.settings(embedding))
      case _: EmbeddingBlock.Reported => Left(EmbeddingBlock.unresolved)
    }
  }
  /** Decoding failures whose message names its keys (never a value), reported as they are. */
  private val namedFailures: Set[String] = IndexingCapacity.namedFailures++EmbeddingBlock.namedFailures++StorageSelection.namedFailures++SearchDoor.namedFailures++NativeStoreSettings.namedFailures+postgresRequired
  /** The failure of a configuration that cannot be decoded: `invalid configuration`, except a failure that names its
    * keys. */
  private[chronicle] def unreadable(failure: io.circe.DecodingFailure): DomainError =
    DomainError("config",if(namedFailures(failure.message)) failure.message else "invalid configuration")
  /** A PostgreSQL configuration file with a declared embedding identity; the server uses [[ConfigFile.read]]. */
  def load(path: String): Config = { val c = Wire.parse(Files.readString(Path.of(path))).as[Config].fold(failure => throw unreadable(failure), identity); c.validate(); c }
  def credential(path: String): String = BoundedSecretFile.read(Path.of(path),16384).stripTrailing()
}
object Password {
  def hash(chars: Array[Char]): String = ponygirls.auth.Password.hash(chars)
  def verify(chars: Array[Char],encoded: String): Boolean = ponygirls.auth.Password.verify(chars,encoded)
}
/** A bearer identity's token: its id and whether it has the account-plane scope OperateJobs (JobOperations). */
final case class TokenAuthority(id: UUID, operateJobs: Boolean)
/** `session`: the id of a browser identity's session in the shared account library's table, as its resolution read it;
  * a re-check judges the session stored under the digest with this id and this owner. */
final case class Identity(user: UserInfo, browser: Boolean, credentialHash: String, token: Option[TokenAuthority] = None, session: Option[String] = None) {
  def requireScope(s: Scope): Unit = Check(user.scopes.contains(s), "forbidden", "scope required")
  def requireBrowser(): Unit = Check(browser, "forbidden", "browser session required")
  /** A token with OperateJobs; any other credential is refused exactly as `requireBrowser` refuses a bearer. */
  def requireJobOperator(): Unit = Check(token.exists(_.operateJobs), "forbidden", "browser session required")
  /** Before `operation` runs: a browser session passes; a bearer only for an operation of the allow-list
    * (JobOperations.admitted) with OperateJobs and Read, and is otherwise refused exactly as `requireBrowser` refuses it. */
  def requireOperator(operation: Operation): Unit = if(!browser) {
    Check(JobOperations.admitted(operation).nonEmpty && token.exists(_.operateJobs), "forbidden", "browser session required")
    requireScope(Scope.Read)
  }
}
/** What the store that made a claim keeps of the claimed attempt between the attempt's calls: where the attempt would
  * resume work that a failure of the job's last attempt stopped, and what the attempt has committed since. The store hands
  * it out with the claim and reads it back from the claim its caller passes to the attempt's other operations; each store
  * has a kind of its own and takes no other. Opaque: a caller carries it with the claim, reads nothing of it and makes
  * none.
  *
  * '''The resume hint.''' What an attempt resumes is in the store, not here: a publication continues from the steps its
  * job's run has staged (SessionArchive, ''Publications''). The hint names one part of a publication's last phase, the
  * one in which the job's last transient failure stopped, so that the next attempt writes that part alone and first:
  * once it is written the attempt has got past its predecessor's failure, which is progress (it restarts the job's count
  * of consecutive failures), although that phase keeps no steps. A hold (`holdTransient`, `holdProvider`) records the
  * part its attempt stopped in; a hold of an attempt that stopped in none keeps the job's earlier hint unless the attempt
  * committed progress, which drops it; `fail`, and what queues the job anew (a retry, a rebuild), drop it. A claim hands
  * the job's hint to its attempt, and a publication uses it only where it continues the staged generation that the
  * failure left and the part is one of its own. */
abstract class ClaimAttempt
object ClaimAttempt {
  /** The attempt of a claim built without a store's claim (tests): nothing is kept with it. */
  def unclaimed(): ClaimAttempt = new ClaimAttempt {}
}
/** `snapshot` is the claimed revision's envelope (no messages, no raw files); `messages` reads its messages by position
  * (ingest-limits spec §5.2.1). `attempt`: the store's own record of the attempt ([[ClaimAttempt]]), carried as it was
  * handed out. `facts`: what the waiting claim order saw of the job under its lock (ClaimOrderContract); None under today's
  * order. */
final case class Claim(jobId: UUID, sessionId: UUID, revision: Int, fence: Long, profile: String, snapshot: IngestRequest, owner: String, targetEpoch: Long, runId: UUID, revisionBinding: RevisionBinding, messages: ClaimedMessages, attempt: ClaimAttempt = ClaimAttempt.unclaimed(), indexingEpoch: Long = 0L, facts: Option[ClaimFacts] = None)
final case class IndexedChunk(chunk: Chunk, vector: Seq[Double])
enum IndexLane { case Annotation,Embedding }
enum ClaimScope {
  case AllOwners
  case Owner(owner: String)
  /** All owners, but take only unclassified jobs and jobs handed to this stage. */
  case ForStage(stage: IndexLane)
}
/** Whether a claim may take a large job (more than LargeJobs.windows): a claim that may not passes one it knows by and
  * defers one it finds while running; the job waits in the queue for a claim that may. Large jobs share lane time, not
  * heap: whatever its size, a job holds a window while it indexes and a batch while it publishes (ingest-limits spec
  * §5.2.7; what was measured of it: ModelAdmission.largeJob). */
enum LargeJobs {
  case Admitted
  case Skipped
}
object LargeJobs {
  val windows: Int = 100
}
/** `indexing.claimOrder`: "source-id" (today's order, the default) or "waiting" (ClaimOrder). */
enum ClaimOrderSetting(val key: String) {
  case SourceId extends ClaimOrderSetting("source-id")
  case Waiting extends ClaimOrderSetting("waiting")
}
object ClaimOrderSetting {
  def parse(value: String): Option[ClaimOrderSetting] = values.find(_.key==value)
}
/** The archive of sources and the queue of their indexing jobs.
  *
  * '''Units of work, and the store's failures.''' Every operation of this port that writes is one atomic unit of work,
  * or a sequence of them that its paragraph states (a claim's two; a publication's start, parts and switch): a unit
  * takes effect whole or not at all, and no reader finds a part of it. Where two units are said to take effect one
  * after the other, or one is said not to take effect inside another (a claim's take and a revision switch of its
  * source; a failure record and a renewal of its job; a switch and a purge of its source), the sentence states the
  * effect, not how a store brings it about. A store may make the later unit wait for the earlier (PostgreSQL, by the
  * rows each holds); a store that cannot make it wait decides the later one against what the earlier left or refuses
  * it, [[StorageFailureClass.ConflictWithWriter]], and nothing of the refused unit exists: its caller makes it again.
  * Such a store may order more units than the port asks for (all that write, whatever they name), and so refuse a
  * unit for one that touched nothing of its own; it never orders fewer. A store may also bound a unit: in how long it
  * lasts ([[StorageFailureClass.DeadlineExceeded]], the common `unit-too-long`: on PostgreSQL the time limit of a
  * statement, on a store that bounds the unit itself its time from the unit's first read to its commit) and in how
  * much it changes ([[StorageFailureClass.UnitTooLarge]], `unit-too-large`; PostgreSQL has no such bound). After either
  * nothing of the unit exists. The units of this port are short and do not grow with the archive, with these
  * exceptions, which a store that bounds a unit has to keep within its bounds by what it puts into the unit: an
  * ingest (the revision's content), a claim (the jobs it ends on its way), and a publication's start and switch (what
  * the job's other runs staged; the generation's tags, the rebuild's retirements). A failure of the store itself is a
  * [[StorageFailure]], whose class says what its caller may assume ([[StorageFailureClass]]).
  *
  * '''Claims and the store's clock.''' A claim gives its caller one attempt of a job until the end of its lease, and
  * charges that attempt to the job's attempts; only a claim that replaces a Running attempt made in another indexing
  * epoch than its owner's current one charges none (it takes that attempt's place, and its charge). Leases and holds
  * are times on the store's own clock, one for every claimer: no caller's clock decides anything in the store (a worker
  * keeps its own, more cautious view of its lease's end). A claim is ''current'' while its owner is enabled and has the
  * claim's target, its source lives with a head revision not older than the claim's, and its job is Running under the
  * claim's fence and run with the lease not ended. Whether the owner's indexing still admits the claim (indexing on, in
  * the indexing epoch of the claim) is no part of ''current'': it decides whether a failure is recorded or the job parked.
  *
  * '''Failure records.''' `fail`, `holdTransient` and `holdProvider` record the failure that ended a claim's attempt. Each
  * is one atomic unit: whatever it writes, it writes only while the claim's job is Running under the claim's fence and
  * run at the write itself, and no claim, renewal, retry, rebuild or revision switch of the job takes effect between
  * that check and the write. A record is written only for a claim that is current at the write and that its owner's
  * indexing admits; a lease that ends while the record is made leaves the job as it was. For a claim that the owner's
  * indexing no longer admits, `fail` and `holdProvider` write no record and park the job instead (see `fail`), whatever
  * the claim's lease, as long as the claim is current in every other respect; `holdTransient` writes nothing for it. For
  * any other claim that is no longer current nothing is written. The first record or parking of an attempt ends the claim
  * (the job is no longer Running under its fence), so an attempt is recorded at most once, however often the call is
  * repeated. What a record decides is [[FailureRecord]]'s, the same for every store.
  *
  * '''Holds.''' A held job is Queued with a time, the hold's end, before which no claim of any claimer takes it; from
  * that time on a claim takes it as any Queued job (a new fence, an attempt charged, the lease in the hold's place). The
  * end is the store's clock at the record plus the delay of Jobs.transientBackoff for the job's count of consecutive
  * failures without progress, one count for both kinds of hold. A failure of an attempt that committed progress (an
  * accepted or kept answer, an accepted part, what a publication saved to resume from) restarts the count at 1; a
  * failure recorded by `fail`, a renewal by an attempt that committed progress, and what queues the job anew for its
  * owner (a retry, a rebuild) return it to 0. Before its end a hold ends when the job itself is queued anew or ended,
  * among others by the owner's retry or rebuild (queued anew at once) and by a newer revision of its source (ended
  * superseded). A hold is the store's state: every archive opened on the store honours it.
  *
  * '''Publications.''' `publishProblems` publishes the passages of a claim's revision as a ''generation'', the indexed
  * content that a view of the source selects (`ContentView`). It writes the generation ''staged'', in parts, and makes
  * it the source's published generation by one ''switch''.
  *  - ''Invisible before the switch.'' No reader reads anything of a staged generation: not through the source's
  *    current view or a view of an earlier generation, not through search, and a view that names the staged generation
  *    is not found.
  *  - ''The switch is all or nothing.'' One atomic unit makes the staged generation the source's published one, whole
  *    and for every reader at once, and its job Complete; where a confirmed owner rebuild asked for the source's earlier
  *    generations to be retired and no publication has done so yet, the same unit retires every other generation of the
  *    source (a view of one answers `indexed-view-retired` from then on). The claim must be current when the unit ends: a
  *    lease that ends inside it leaves nothing of it. No revision switch, purge, rebuild or other switch of the source
  *    takes effect inside it.
  *  - ''Monotonic.'' A switch replaces the source's published generation by one of the same or of a newer revision,
  *    never by one of an older revision: a publication that meets a published generation of a newer revision than its
  *    claim's publishes nothing, and its job ends superseded.
  *  - ''Resumable.'' A staged generation belongs to its job's run. It is written in two phases of steps (the passages
  *    with their spans, then the pieces; the steps are `ProblemRows`'), each in parts: a part is written whole, together
  *    with the step at which a repeat starts, or not at all, and each written part is progress of its attempt. A part that
  *    the store fails, or cuts at the time limit it enforces on a publication's operation, leaves nothing of itself; the
  *    parts before it stay. A repeat is a publication by a claim of the same job and run (a later attempt, of any
  *    process), over the same parent and under the same metadata horizon: it asks `rows` for the first step whose rows
  *    are not all written and writes from there, that step's rows again (so a step's rows must be the same each time; a
  *    store keeps a row as first written, and a passage's final values when it closes). A last phase, which keeps no
  *    steps, makes the staged pieces searchable (still invisible) and is written anew by every repeat, the part named by
  *    the attempt's resume hint first ([[ClaimAttempt]]). A store that makes a piece searchable as it stages it, and
  *    visible only through the published generation that holds it, has no last phase, and its resume hint names
  *    nothing. Then the switch, once: after it the job is Complete and no claim
  *    of it is current. A publication of another run of the job (a Complete job's retry, a rebuild), over another parent
  *    or under another horizon continues nothing: what the job had staged before is abandoned at its start. Embedding
  *    parts of the run that are discarded (`discardCheckpoints`) make its staged pieces be written again from the first
  *    step. Two attempts of one job never add parts to the job's staged generation at once, and nothing that an
  *    attempt writes after its successor began its own staging becomes part of a generation. A store on which a part
  *    in flight can still complete when its attempt has lost the job (PostgreSQL, below) keeps this by making the
  *    successor wait for that part, within a bound: a publication that then still finds an earlier attempt of its job
  *    writing fails with a [[StorageFailure]] of class LeftoverStaging and has written nothing. A store that records a
  *    part only under a current claim keeps it by that record: what an attempt that lost its job still writes is
  *    never recorded, so it is no part of any generation, cannot become visible, and is removed by the store; such a
  *    store never raises LeftoverStaging.
  *  - ''A claim that is no longer current publishes nothing.'' The start and the switch need a current claim that its
  *    owner's indexing admits (indexing on, in the claim's indexing epoch). A part between them is begun only while
  *    the owner's indexing admits the claim, the claim's job is Running under the claim's fence and run with its lease
  *    not ended, and the run owns the staged generation, which it then owns until the part ends. A store need not
  *    fence the part's own write. On one that does not (PostgreSQL), a part in flight when the lease ends or the job
  *    is claimed again may still complete: it writes rows of its run, which a later claim of that run would write
  *    alike, and a later attempt begins its own staging only after it has ended (or fails LeftoverStaging, as above).
  *    A store may fence it: there a part in flight when the lease ends is not written, nothing of it is part of the
  *    generation, and the next attempt writes it. Either way an attempt that lost its job stops at its next part at
  *    the latest, and the switch decides again. A publication of a claim that the owner's indexing no longer admits stages
  *    and switches nothing from then on, wherever it stands (at its start, at a part, at the switch): it answers false
  *    and leaves the job as it is, and the record of the attempt then parks the job (`fail`). What a publication staged
  *    stays staged and invisible for the job's run, a later claim of which continues it. A staged generation that no
  *    run continues is removed, and no read of the archive's content tells: the job's own, of its other runs, at the
  *    start of the job's next publication; one whose job ended or was retried as another run, by the store's
  *    maintenance; a source's, with its purge. The removal is the deletion of a generation: it advances the security
  *    epoch ([[AccessEpochs]]), so a caller that holds a reading of that epoch across it asks again.
  *  - ''Incremental generations.'' `publicationParent` names the published generation that a claim's publication may
  *    continue as the next ''version'' of its ''lineage''; a publication without a parent is a ''root'', version 0 of a
  *    lineage of its own. An incremental publication stages the rows from its parent's ''cut'' on (the parent's last
  *    window with the passage open there, and all that follows) and, before the cut, the pieces of that passage whose
  *    summary or tags its windows change; every other row it holds is the parent's, shared and never written again. Of
  *    its parent it reads, through `ProblemRows.Stored`, the summary and tags of pieces and the pieces it writes again,
  *    which the parent must hold as its lineage's latest version (`stale-claim` otherwise). At the switch the parent must
  *    still be the source's published generation: otherwise nothing is published and the staged generation is abandoned
  *    (the job's next attempt asks for its parent again). A version reads as a root of the same revision, from the same
  *    accepted work and under the same horizon, reads: the same passages, spans and pieces in the same order, up to the
  *    ids of rows, which name the run that wrote each. The parent stays what it was: a view of it reads as before the
  *    switch. No row that a version holds is removed while a view of that version can be read, so a parent is retired
  *    only together with the versions that continue it (an explicit rebuild's publication retires them all at once).
  *
  * '''Retirement.''' After a switch some of what the store keeps has no reader left: what made a replaced generation,
  * or the pieces an incremental version wrote again, searchable; the content of generations that a rebuild's
  * publication retired; and the embedding parts of the claim's run, which ended with its switch ([[IndexCheckpoints]],
  * ''What is kept''). `retire` removes it, as the store's maintenance does for what `retire` left and for the embedding
  * parts of the runs that ended without a switch. Neither changes what a read of a session or of a raw file answers,
  * nor a hit of a search; whether a semantic search is answered at all can depend on them ([[StorageMaintenance]],
  * ''Search''). */
trait SessionArchive extends IndexCheckpoints with JobClaims with PrefixClaims {
  def knownProfiles: Set[String]
  /** Optional read-only aggregate indexing progress summary for the signed-in owner (PostgreSQL). */
  def indexingProgress(owner: String): Option[Json] = None
  /** With each revision it stores, the archive stores the revision's lexical projection, which the archive index's
    * literal matching reads: of each message text and of each metadata value (ArchiveProjection.metadataValues), the
    * fragments of its case fold, ArchiveProjection.fragments of [[TextFold.fold]]. The fold and the cut are stored data
    * that the port fixes (owner decision Q254): every backend stores the same fragments.
    *
    * Beside part uploads ([[UploadStore]]): while the source has a live upload attempt the ingest is refused
    * `upload-busy`; it takes effect before or after each operation of the source's attempts, never between the steps
    * of one; and its request ids are one name space with the uploads' of the source (`conflict` under one that an
    * upload committed). The commit of an attempt is this operation's head switch. */
  def ingest(owner: String, request: IngestRequest): IngestReceipt
  /** [[SessionReads.session]], which states it: here for a caller of this port that reads what a publication left. */
  def session(reader: String, id: UUID): SessionInfo
  /** Returns a claimed job to the queue without counting the attempt, recording its window count. A job whose source has
    * a newer revision ends superseded instead and false is returned. */
  def defer(claim: Claim, totalWindows: Int): Boolean
  /** A fenced, non-failure release to a different stage. Refund the take, clear lease and progress, keep the same
    * run, accepted work, retry history and position, and queue under a new fence. A stale claim does nothing and
    * returns false. As for defer, an older revision ends superseded rather than rejoining the queue. The target is
    * a scheduling hint only: a worker must still revalidate all inputs and decisions before dispatch and publication. */
  def handoff(claim: Claim,next: IndexLane): Boolean
  /** Renews the lease of a claim that is current: its end becomes `leaseSeconds` after the store's clock at the
    * renewal, and true is answered; false, and nothing is written, for a claim that is no longer current. A renewal by
    * an attempt that committed progress returns the job's count of consecutive failures to 0 (''Holds''). A renewal is
    * one short unit. Where a store can, it keeps what lasts long out of a renewal's way, so that a lease is not lost
    * to the store's own work; the port does not promise it of every store and every configuration. PostgreSQL, with
    * a pool of more than one connection, keeps capacity for renewals that no other work takes (they wait for a
    * connection behind no publication's statements, failure records or other units), and a renewal waits there only
    * for a unit that holds a row its claim is checked against; with a pool of one connection it has one admission for
    * everything, and a statement that lasts long, a publication's among them, delays renewals too. A store that
    * orders its units of work lets a renewal wait for the units in front of it, each short (on ClickHouse what lasts
    * long, a publication's parts and a revision's content, is written outside units; on MongoDB it is written in
    * units of its own, each within the bounds of what one unit of that store holds), and may refuse it for another
    * process's commit ([[StorageFailureClass.ConflictWithWriter]]), after which the lease is as it was and the caller
    * renews again. A worker renews long before the lease's end (Worker.Leases) for all of these. */
  def renew(claim: Claim, leaseSeconds: Int): Boolean
  /** Final authorization after model request admission. This transaction ends before dispatch. */
  def authorizeModelDispatch(claim: Claim): Unit
  def progress(claim: Claim, completedWindows: Int, totalWindows: Int): Boolean
  /** Publishes the claim's revision from `rows` (''Publications'' above; ingest-limits spec §5.2.4): stages what its job's
    * run has not staged yet, part by part, and switches. True when this call switched: the generation is the source's
    * published one and the job is Complete. False when nothing became visible by this call: the claim is not, or is no
    * longer, current; or its owner's indexing no longer admits it; or its job ended superseded under a published
    * generation of a newer revision; or the publication's parent was no longer the published generation at the switch.
    * False as well when an earlier call of the claim already switched (the claim is no longer current then): the answer
    * does not tell these apart. `invalid` when the claim's profile publishes no passages or a piece's vector is not of
    * the configured dimensions. A failure of the store inside a part is a [[StorageFailure]]; whatever its class, the
    * parts written before it stay staged. So a publication that the store refused because another writer committed
    * first ([[StorageFailureClass.ConflictWithWriter]]) is made again by its caller as a repeat is: it continues
    * after the parts that are written. */
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean
  /** The published generation that the claim's publication may continue as the next version of its lineage (ingest-limits
    * spec §5.6.2, eligibility), None for a full publication (a root). Some only when all of this holds: incremental
    * publication is configured (`indexing.incrementalPublication`); the source's published generation is a version of a
    * lineage that recorded a cut under the configured metadata horizon, was published for the claim's profile and is not
    * retired; the claim's revision is that generation's revision or continues it by appends alone (each revision between
    * them kept its predecessor's messages and raw and added to them, as its ingest decided), holding at least its
    * messages; the claim's run is not a confirmed owner rebuild's (which replaces the accepted work), and no explicit
    * rebuild's retirement of the source's earlier generations is still open at this publication. The cut it returns is
    * continued by the claim's run. A caller passes the answer on with its rows (`ProblemRows.parent`); the switch checks
    * again that the parent is still published. */
  def publicationParent(claim: Claim): Option[PublicationParent]
  /** Removes what the switches of the claim's source left without a reader (''Retirement'' above; ingest-limits spec
    * §5.2.4), and the embedding parts of the claim's own run if that run has ended (those of a run that has not, a
    * claim that did not switch among them, stay), in bounded steps. It may fail or be interrupted at any step and be
    * repeated; the store's maintenance completes what it leaves. A store that keeps nothing of the kind does nothing. */
  def retire(claim: Claim): Unit
  /** Records a failure of the claim's attempt that is charged to it (FailureRecord.failure), with its code and, if given,
    * its stage: the job Failed when the attempt was its last (Jobs.attemptLimit) or the code is terminal; ended superseded
    * when it is of an older revision than its source's head (such a job is never queued again); otherwise Queued again at
    * once, without a hold, its progress counts cleared. The count of consecutive failures returns to 0. A claim that the
    * owner's indexing no longer admits is parked instead: Queued at once with a new fence and its attempt refunded (or
    * ended superseded under a newer head), whatever its lease. Any other claim that is no longer current changes nothing,
    * and nothing tells the caller so. */
  def fail(claim: Claim, code: String): Unit
  def fail(claim: Claim, code: String, stage: IndexingStage): Unit
  /** Records a transient storage failure of the claim's attempt (restart-robustness spec §4), which is not charged to the
    * job (FailureRecord.transient):
    *  - `Held(consecutive, nextAttempt)`: the job is held until `nextAttempt` with the code Jobs.transientCode and
    *    `stage`, the claim's attempt refunded, its progress counts cleared;
    *  - `Exhausted(consecutive)`: the failure was the last the count allows (Jobs.transientBackoff.limit in a row): the job
    *    is Failed with that code, the attempt refunded all the same;
    *  - `Ended`: nothing is held. Either the job is of an older revision than its source's head and ended superseded, or
    *    the claim is no longer current, or its owner's indexing no longer admits it, and nothing was written.
    * Such a claim, for which nothing is written, whose job still stands as a record of this attempt left it (under the
    * claim's fence and run, Queued or Failed with that code) is answered with that record, `Held` or `Exhausted`: a caller
    * that did not learn the outcome of a try calls again.
    *
    * `deadline` bounds the whole try, its waiting for the store included: the record is written by then, or the try fails
    * with a [[StorageFailure]] whose class says what may be assumed of it. A try cut at the deadline may have written the
    * record (`OutcomeUnknown`); after any failure the same call may be made again, and a record already written is
    * answered as above, not written twice. */
  def holdTransient(claim: Claim, stage: Option[IndexingStage], deadline: Deadline): TransientOutcome
  /** Records a classified model-provider failure of the claim's attempt (`indexing.providerBackoff`, ProviderBackoff;
    * FailureRecord.provider), with the failure's code and stage. A refusal's attempt is refunded, a charged failure's is
    * kept:
    *  - `Failed(consecutive, Some(limit))`: the call used its window's last reservation, or the failure was the last the
    *    count allows, or it is charged and the attempt was the job's last: the job is Failed with the failure's code (a
    *    job of an older revision too);
    *  - `Held(consecutive, nextAttempt)`: otherwise the job is held until `nextAttempt`, its progress counts cleared;
    *  - `Parked`: the owner's indexing no longer admits the claim: parked as `fail` parks it;
    *  - `Ended`: nothing is recorded. Either the job is of an older revision than its source's head, would have been
    *    held and ended superseded, or the claim is no longer current and nothing was written.
    * A claim that is no longer current whose job still stands as a record of this attempt left it (under the claim's fence
    * and run, held or Failed, with the failure's code) is answered with that record, `Held` or `Failed(consecutive, None)`,
    * and nothing is written; only while the owner's indexing no longer admits the claim the answer is `Ended` then.
    * `deadline` is `holdTransient`'s. With the flag off no worker calls it. */
  def holdProvider(claim: Claim, failure: ProviderFailure, deadline: Deadline): ProviderOutcome
}
object SnapshotProjection {
  def text(value: String): String = value.replace("\u0000", "\\u0000")
  def apply(r: IngestRequest): IngestRequest = {
    val m=r.metadata
    r.copy(metadata=m.copy(title=text(m.title),project=m.project.map(text),gitRemote=m.gitRemote.map(text),gitBranch=m.gitBranch.map(text),gitCommit=m.gitCommit.map(text),producer=text(m.producer),model=m.model.map(text),tags=m.tags.map(text)),messages=r.messages.map(m => m.copy(text=text(m.text))))
  }
}
/** A whole `/api/ingest` request, through the rules part uploads share (UploadValidation). */
object SnapshotValidation {
  import UploadValidation.{scalar,structured}
  def validate(r: IngestRequest, c: Config): Unit = {
    Check(r.expectedRevision >= 0 && r.files.nonEmpty && r.files.size <= c.maxFiles && r.messages.size <= c.maxMessages, "invalid", "snapshot limits")
    UploadValidation.source(r.source)
    structured(r.digest)
    UploadValidation.metadata(r.metadata)
    Check(r.files.map(_.path).distinct.size == r.files.size, "invalid", "duplicate files")
    var recordCount = 0
    val rawIds = Set.newBuilder[String]
    r.files.foreach { f =>
      UploadValidation.path(f.path); structured(f.sha256); scalar(f.content)
      Check(f.content.getBytes(UTF_8).length <= c.maxFileBytes, "invalid", "invalid file")
      Check(Wire.hash(f.content) == f.sha256, "invalid", "invalid file digest or JSONL")
      recordCount += UploadValidation.records(f.content)(rawIds ++= _)
    }
    Check(Wire.hash(r.files.map(_.content).mkString) == r.digest, "invalid", "source digest mismatch")
    Check(r.messages.map(_.id).distinct.size == r.messages.size, "invalid", "duplicate message IDs")
    val ids = r.messages.map(_.id).toSet ++ rawIds.result()
    r.messages.foreach { m =>
      UploadValidation.message(m)
      Check(m.recordIndex < recordCount && m.parentId.forall(ids.contains),"invalid","invalid message provenance")
    }
  }
}
