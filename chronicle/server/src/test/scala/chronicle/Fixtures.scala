package chronicle
import cats.effect.{IO,Resource}
import chronicle.api.*
extension (archive: SessionArchive) {
  def publish(claim: Claim,chunks: List[IndexedChunk]): Boolean = archive.publishProblems(claim,TestPublications.from(claim,chunks))
  /** An in-memory publication validated by the oracle against the claimed messages (read without an admission), staged as
    * one step and switched to, then the replaced generation's search rows retired, as the worker publishes. */
  def publishProblems(claim: Claim,publication: ProblemsPublication): Boolean = {
    // The archive checks the vectors' dimensions against its configuration.
    publication.validate(claim,publication.chunks.headOption.fold(0)(_.vector.size),ProblemPassages.Source(claim.messages.reader(TestFetch.unadmitted)))
    val published=archive.publishProblems(claim,ProblemsPublication.rows(publication))
    if(published) archive.retire(claim)
    published
  }
}
/** Message fetching without an admission or a per-message bound (production fetching is the Worker's). */
object TestFetch {
  val unadmitted: MessageFetch = MessageFetch(Long.MaxValue,new LargeDecodes { def apply[A](decode: => A): A = decode })
}
extension (messages: ClaimedMessages) {
  /** Every claimed message, decoded at once (production reads them per window). */
  def decoded: List[Message] = {
    val reader=messages.reader(TestFetch.unadmitted)
    Iterator.unfold(0)(from => Option.when(from<reader.count)(reader.read(from)).map(read => (read,from+read.size))).flatten.toList
  }
}
import java.nio.file.{Files,Path}
import java.util.UUID
import scala.concurrent.duration.*
import ponygirls.runtime.{JdbcConnectionFactory, JdbcLimits}
import java.sql.DriverManager
import java.util.Properties
object Fixtures {
  private val signInClient = "192.0.2.250"
  /** `verify` with an admission of a sign-in window of its own (fix 1: every password verification of a caller without a
    * session takes one), outside HTTP; its failure is raised as it is. */
  def admitted[A](verify: ponygirls.auth.LoginAttempt => A): A =
    new ponygirls.auth.AttemptLimiter(1,1,java.time.Clock.systemUTC()).signIn(signInClient)(attempt => cats.effect.IO.blocking(verify(attempt)))(_ => true)
      .unsafeRunSync()(using cats.effect.unsafe.implicits.global).fold(_ => throw new IllegalStateException("a sign-in window of its own refused its first attempt"),identity)
  /** A sign-in as the legacy route makes it, with an admission of its own: the session of `request`, or its refusal raised. */
  def signIn(auth: Auth,request: LoginRequest): (LoginResponse,String) = admitted(attempt => Auth.established(auth.legacyLogin(attempt,request,None)))
  /** A browser session planted by SQL in the shared account table (`ponygirls_account_sessions`), as a sign-in of
    * `owner` under the fixture's password hash leaves it, but for its end: `expires` is an SQL expression, `NULL` for
    * a session without an end. Its id. */
  def plantSession(c: java.sql.Connection,owner: String,digest: String,expires: String="NULL"): String = {
    val id="session-"+UUID.randomUUID()
    Sql.exec(c,s"INSERT INTO ponygirls_account_sessions(id,owner,digest,password_identity,expires_at) VALUES(?,?,?,?,$expires)",id,owner,digest,Wire.hash(syntheticPasswordHash))
    id
  }
  /** A token planted by SQL in the shared account table (`ponygirls_account_tokens`), as a mint by `owner` leaves the
    * token `info` describes, for the secret of `digest`: its id in the canonical text, its name, its typed scopes in
    * their order with the job-operation right after them as the scope `OperateJobs`, its time of creation and whether
    * it is revoked; `managed` for a token that configuration manages. */
  def plantToken(c: java.sql.Connection,info: TokenInfo,owner: String,digest: String,operateJobs: Boolean=false,managed: Boolean=false): Unit = {
    val scopes=(info.scopes.map(_.toString)++Option.when(operateJobs)(JobOperations.scope)).mkString("{",",","}")
    Sql.exec(c,"INSERT INTO ponygirls_account_tokens(id,owner,digest,name,created_at,revoked,scopes,managed) VALUES(?,?,?,?,?::timestamptz,?,?::text[],?)",
      info.id.toString,owner,digest,info.name,info.createdAt,info.revoked,scopes,managed)
    ()
  }
  def rebuild(db: Database,owner: String): OwnerReindexOutcome = {
    val service=new PostgresOwnerReindex(db); val plan=service.preview(owner)
    service(owner,UUID.randomUUID(),plan.targetProfile,plan.selectionHash,true)
  }
  /** Runs `body` while the generation carries an old-format label without being retired (a leftover: only a dropped
    * current-format check admits one), then restores the label and, by a start, the check. */
  def leftover(db: Database,generation: UUID)(body: => Unit): Unit = {
    def label(format: PassageFormat): Unit = db.transaction { c => Sql.exec(c,"UPDATE ch_generations SET passage_format=? WHERE id=?",format.toString,generation); () }
    db.transaction(c => Sql.exec(c,"ALTER TABLE ch_generations DROP CONSTRAINT ch_generations_current_format_check"))
    label(PassageFormat.LegacyAnnotations)
    try body finally { label(PassageFormat.ContextAwareProblems); db.initialize() }
  }
  // Exact accounted infrastructure statement (the pool's reset at each borrow), not a wildcard SQL exclusion.
  val runtimeSetupSql = "DISCARD ALL; SELECT set_config(v.name,least(coalesce(nullif((extract(epoch from current_setting(v.name)::interval)*1000)::bigint,0),v.bound),v.bound)::text,false) " +
    "FROM (VALUES ('statement_timeout',?::bigint),('lock_timeout',?::bigint),('idle_in_transaction_session_timeout',?::bigint)) v(name,bound)"
  val databasePassword = "chronicle-test-password"
  // Preserve the existing 30s public archive statement budget and >5s renewal
  // waits. Infrastructure lock/idle bounds must not silently preempt those APIs.
  val databaseLimits = JdbcLimits(8,32,5.seconds,5.seconds,30.seconds,35.seconds,60.seconds,35.seconds)
  /** Proxies/schema options are fixture-only real-JDBC probes. Production validation
    * still accepts only a queryless PostgreSQL URL and receives identical properties.
    */
  def database(config: Config, profiles: IndexProfileCatalog): Database = {
    val offset = config.jdbcUrl.indexOf("jdbc:postgresql://")
    require(offset >= 0, "fixture must wrap real PostgreSQL")
    val canonicalUrl = config.jdbcUrl.substring(offset).takeWhile(_ != '?')
    if (canonicalUrl == config.jdbcUrl) new Database(config,profiles)
    else {
      val probe = new JdbcConnectionFactory {
        def open(url: String,properties: Properties): java.sql.Connection = DriverManager.getConnection(config.jdbcUrl,properties)
      }
      val canonical = config.copy(jdbcUrl=canonicalUrl)
      // The decorated URL belongs only to the explicit transport probe. Domain
      // initialization still validates an ordinary production-shaped configuration.
      Database.withFactory(canonical,profiles,probe)
    }
  }
  /** A start's initialize of `config` on a runtime of its own, closed afterwards. */
  def initialize(config: Config): Unit = scala.util.Using.resource(new Database(config,IndexProfileCatalog.current(config)))(_.initialize())
  /** Two archives on one search path: `run` receives the name of a new schema and a database of `config` whose
    * connections have that schema first on their path and `public`, where the archive of `config` is, behind it (a
    * production URL has no parameters; a role's search path gives the same there). Nothing has started it: a start
    * makes its relations in the new schema. The schema is dropped afterwards, with what `run` made in it. */
  def ownSchema(config: Config,profiles: IndexProfileCatalog)(run: (String,Database) => Unit): Unit = {
    val schema="own_"+UUID.randomUUID().toString.replace("-","")
    def owner(sql: String): Unit = scala.util.Using.resource(DriverManager.getConnection(config.jdbcUrl,config.databaseUser,databasePassword))(c => scala.util.Using.resource(c.createStatement())(_.execute(sql)))
    owner(s"CREATE SCHEMA $schema")
    try scala.util.Using.resource(database(config.copy(jdbcUrl=config.jdbcUrl+(if(config.jdbcUrl.contains("?")) "&" else "?")+"currentSchema="+schema+",public"),profiles))(run(schema,_))
    finally owner(s"DROP SCHEMA $schema CASCADE")
  }
  // PBKDF2 at the production iteration count costs ~150 ms: once per JVM, not once per config().
  private lazy val syntheticPasswordHash = Password.hash("synthetic".toCharArray)
  private val configPrefix="chronicle-test-"
  private def fixtureJdbcUrl: String = PostgresAdapter.named().getOrElse("jdbc:postgresql://127.0.0.1:55438/postgres")
  /** The fixtures' configuration. Its JDBC URL is the one that the runner names for this JVM, refused unless the
    * runner's marker names it (PostgresAdapter.named: the fixtures' safety interlock, asked here because every
    * database that a suite opens is named by a configuration made here); outside a runner, a fixed URL for the
    * suites that open no database. */
  def config(): Config = configIn(fixtureJdbcUrl,Files.createTempDirectory(configPrefix))
  /** Acquire the directory before provisioning, so a failed write also releases the files already created. */
  def scopedConfig: Resource[IO,Config] = fs2.io.file.Files[IO].tempDirectory(None,configPrefix,None)
    .evalMap(directory => IO.blocking(configIn(fixtureJdbcUrl,directory.toNioPath)))
  private def configIn(jdbcUrl: String,dir: Path): Config = {
    val credential = dir.resolve("secret"); Files.writeString(credential,"")
    val databaseCredential = dir.resolve("database-password"); Files.writeString(databaseCredential,databasePassword+"\n")
    val hash = dir.resolve("password"); Files.writeString(hash,syntheticPasswordHash)
    Config("127.0.0.1",8448,"http://127.0.0.1:8448",false,jdbcUrl,"postgres",databaseCredential.toString,List("a","b","c").map(id => UserConfig(id,id,hash.toString,true,false)),8388608,16,4194304,10000,43200,ModelConfig("http://127.0.0.1:1/chat","model","v1",credential.toString,1,65536,AnnotationRequestPolicy("strict-json-schema:responseTokens2048",2048,io.circe.Json.obj())),EmbeddingConfig("http://127.0.0.1:1/embedding","embed","v1",credential.toString,1,65536,3,"query: ","passage: ",false),false,Nil,IndexingCapacity.defaults,databaseLimits,None,8388608,Config.defaultIndexingBudgetBytes,None)
  }
  def snapshot(): IngestRequest = {
    val raw = """{"type":"session","id":"session","version":3}
{"type":"model_change","id":"meta","parentId":null,"modelId":"test"}
{"type":"message","id":"u","parentId":"meta","message":{"role":"user","content":[{"type":"text","text":"synthetic PostgreSQL archive"}]}}
"""
    IngestRequest(UUID.randomUUID(),SourceIdentity(UUID.randomUUID().toString,"native",SourceFormat.Pi,"session",None),0,Wire.hash(raw),Completion.Quiescent,false,Metadata("synthetic",Some("project"),None,None,Some("main"),None,"pi",None,Some("2026-01-01T00:00:00Z"),None,List("synthetic")),List(Message("u",Some("meta"),"user","synthetic PostgreSQL archive",None,2)),List(RawFile("session.jsonl",Wire.hash(raw),raw)))
  }
}
