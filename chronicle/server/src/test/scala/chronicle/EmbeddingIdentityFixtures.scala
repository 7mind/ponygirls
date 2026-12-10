package chronicle

import cats.effect.{Deferred,IO}
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import distage.*
import io.circe.Json
import izumi.logstage.api.Log
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse}
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import ponygirls.retrieval.{Adoption,EmbeddingManifest,ManifestDetails,ManifestSource}
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the cases of the embedding identity share (docs/drafts/20261205-0030-embedding-models/u6-chronicle-identity-design.md):
  * a configuration file's JSON for a fixture's configuration, with a declared or a reported `embedding` block; the
  * manifest a publisher reports for a configuration's embedding space; a server through Chronicle's own stages
  * (`Main.served`) on the suite's database against the loopback model stub (ProviderStub); and what the cases read of
  * the database. */
object IdentityCases extends munit.Assertions {
  /** A watch that asks often, so that a case sees a transition of the binding within its bound. The production watch
    * is asserted by EmbeddingBlockTest. */
  val watch: EmbeddingIdentity.Watch = EmbeddingIdentity.Watch(100.millis,2.seconds)
  /** The bound of a case's wait for something the server does by itself (a start, an indexing job, a transition). */
  val bound: FiniteDuration = 60.seconds
  /** What a service that serves the embedding space of `config` reports: the space, and the details of a model whose
    * native width is the space's. */
  def manifest(config: Config): EmbeddingManifest = {
    val dimensions=config.embedding.dimensions
    EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),Some(ManifestDetails("Synthetic Embedder","ab"*32,"stub 1","float32","mean",8192,dimensions,List(dimensions))))
  }
  /** `config` with another embedding space of the same dimensions. */
  def revised(config: Config,revision: String): Config = config.copy(embedding=config.embedding.copy(revision=revision))

  private def s(value: String): Json = Json.fromString(value)
  private def access(config: Config): List[(String,Json)] = {
    val e=config.embedding
    List("endpoint"->s(e.endpoint),"credentialFile"->s(e.credentialFile),"timeoutSeconds"->Json.fromInt(e.timeoutSeconds),"maxResponseBytes"->Json.fromInt(e.maxResponseBytes))
  }
  /** The `embedding` block that declares what `config` states. */
  def declared(config: Config): Json = {
    val e=config.embedding
    Json.obj((access(config)++List("model"->s(e.model),"revision"->s(e.revision),"dimensions"->Json.fromInt(e.dimensions),"sendDimensions"->Json.fromBoolean(e.sendDimensions),
      "queryPrefix"->s(e.queryPrefix),"documentPrefix"->s(e.documentPrefix)))*)
  }
  /** The `embedding` block of `config`'s access whose identity the service at `manifestUrl` reports. */
  def reported(config: Config,manifestUrl: String): Json = Json.obj((access(config):+("manifestUrl"->s(manifestUrl)))*)
  /** A configuration file's JSON: the settings of `config` (without accounts and static tokens, which a fixture's
    * configuration has none of) and the block `embedding`. */
  def json(config: Config,embedding: Json): Json = {
    require(config.accounts.isEmpty && config.staticTokens.isEmpty,"the rendering has no accounts and no static tokens")
    val limits=config.databaseLimits; val i=config.indexing; val a=config.annotation
    Json.obj(
      "listenHost"->s(config.listenHost),"listenPort"->Json.fromInt(config.listenPort),"allowedOrigin"->s(config.allowedOrigin),"secureCookies"->Json.fromBoolean(config.secureCookies),
      "allowInsecureHttp"->Json.fromBoolean(config.allowInsecureHttp),"jdbcUrl"->s(config.jdbcUrl),"databaseUser"->s(config.databaseUser),"databasePasswordFile"->s(config.databasePasswordFile),
      "databaseLimits"->Json.obj("maxConnections"->Json.fromInt(limits.maxConnections),"maxQueued"->Json.fromInt(limits.maxQueued),"queueTimeoutMs"->Json.fromLong(limits.queueTimeout.toMillis),
        "connectTimeoutMs"->Json.fromLong(limits.connectTimeout.toMillis),"statementTimeoutMs"->Json.fromLong(limits.statementTimeout.toMillis),"lockTimeoutMs"->Json.fromLong(limits.lockTimeout.toMillis),
        "idleTransactionTimeoutMs"->Json.fromLong(limits.idleTransactionTimeout.toMillis),"socketTimeoutMs"->Json.fromLong(limits.socketTimeout.toMillis),"startWaitMs"->Json.fromLong(config.databaseStartWaitMs)),
      "users"->Json.fromValues(config.users.map(u => Json.obj("id"->s(u.id),"login"->s(u.login),"passwordHashFile"->s(u.passwordHashFile),"enabled"->Json.fromBoolean(u.enabled),"admin"->Json.fromBoolean(u.admin)))),
      "maxBodyBytes"->Json.fromInt(config.maxBodyBytes),"maxFiles"->Json.fromInt(config.maxFiles),"maxFileBytes"->Json.fromLong(config.maxFileBytes),"maxMessages"->Json.fromInt(config.maxMessages),
      "sessionTtlSeconds"->Json.fromInt(config.sessionTtlSeconds),"maxRawReadBytes"->Json.fromLong(config.maxRawReadBytes),"maxIndexingBudgetBytes"->Json.fromLong(config.maxIndexingBudgetBytes),
      "maxRecordBytes"->Json.fromLong(config.maxRecordBytes),
      "indexing"->Json.obj("annotationSessions"->Json.fromInt(i.annotationSessions),"embeddingRequests"->Json.fromInt(i.embeddingRequests),"embeddingBatchSize"->Json.fromInt(i.embeddingBatchSize),
        "incrementalPublication"->Json.fromBoolean(i.incrementalPublication),"metadataHorizonWindows"->Json.fromInt(i.metadataHorizonWindows),"annotationContinuations"->Json.fromBoolean(i.annotationContinuations),
        "claimOrder"->s(i.claimOrder.key),"bulkLanes"->Json.fromInt(i.bulkLanes),"providerBackoff"->Json.fromBoolean(i.providerBackoff)),
      "annotation"->Json.obj("endpoint"->s(a.endpoint),"model"->s(a.model),"revision"->s(a.revision),"credentialFile"->s(a.credentialFile),"timeoutSeconds"->Json.fromInt(a.timeoutSeconds),
        "maxResponseBytes"->Json.fromInt(a.maxResponseBytes),"requestPolicy"->Json.obj("identity"->s(a.requestPolicy.identity),"responseTokens"->Json.fromInt(a.requestPolicy.responseTokens),"body"->a.requestPolicy.body)),
      "embedding"->embedding)
  }
  /** The file of `config` with its identity declared; the rendering is checked: the file states `config`. */
  def declaredFile(config: Config): ConfigFile = {
    val file=ConfigFile.parse(json(config,declared(config)))
    assertEquals(file.resolved(EmbeddingManifest(EmbeddingSpaceDescriptor.from(config.embedding),None)),config,"the rendered file states the fixture's configuration")
    file
  }
  /** The file of `config`'s settings whose identity the stub reports. */
  def reportedFile(config: Config,stub: ProviderStub): ConfigFile = ConfigFile.parse(json(config,reported(config,stub.manifestUrl)))
  /** The file as a server's command reads it; the file is removed afterwards. */
  def written[A](content: Json)(use: String => A): A = {
    val directory=java.nio.file.Files.createTempDirectory("chronicle-identity-"); val path=directory.resolve("config.json")
    java.nio.file.Files.writeString(path,content.noSpaces)
    try use(path.toString) finally { java.nio.file.Files.deleteIfExists(path); java.nio.file.Files.delete(directory) }
  }
  /** A run of the deployed entry point in process: exit code, stdout, the lines of stderr. */
  def command(arguments: String*): (Int,String,List[String]) = {
    val (out,err,originalOut,originalErr)=(new java.io.ByteArrayOutputStream(),new java.io.ByteArrayOutputStream(),System.out,System.err)
    val utf8=java.nio.charset.StandardCharsets.UTF_8
    try {
      System.setOut(new java.io.PrintStream(out,true,utf8)); System.setErr(new java.io.PrintStream(err,true,utf8))
      val exit=Main.run(arguments.toList).unsafeRunSync()
      (exit.code,out.toString(utf8),err.toString(utf8).linesIterator.toList)
    } finally { System.setOut(originalOut); System.setErr(originalErr) }
  }

  /** The server's own embedder, with the answers `held` counted that its lanes were given when they asked before a
    * claim (Embedder.onHold; Worker.step is its one caller). Every request is the inner embedder's. */
  private final class AskedEmbedder(inner: Embedder,held: AtomicInteger) extends Embedder {
    def documents(owner: String,text: List[String]): IO[List[List[Double]]] = inner.documents(owner,text)
    def query(owner: String,text: String): IO[List[Double]] = inner.query(owner,text)
    override def onHold: IO[Boolean] = inner.onHold.flatTap(answer => IO { if(answer) held.incrementAndGet(); () })
    override private[chronicle] def documentsGuarded(owner: String,text: List[String],beforeDispatch: IO[Unit]): IO[List[List[Double]]] = inner.documentsGuarded(owner,text,beforeDispatch)
    override private[chronicle] def queryGuarded(owner: String,text: String,beforeDispatch: IO[Unit]): IO[List[Double]] = inner.queryGuarded(owner,text,beforeDispatch)
  }
  /** A serving server of a case: its port, the lines of its log, the claims its worker's lanes made, and how often a
    * lane that asked before a claim was told that embedding is held (`heldAnswers`: a lane told so makes no claim in
    * that iteration). */
  final class Running(val port: Int,logged: ConcurrentLinkedQueue[String],val claims: AtomicInteger,val heldAnswers: AtomicInteger) {
    def lines: List[String] = logged.asScala.toList
    /** The lines of the archive's start, as the server logs them once it listens. */
    def startLines: List[String] = lines.filter(_.startsWith("chronicle start ")).map(_.stripPrefix("chronicle start "))
    /** A search of the token's owner over MCP, the server's own transport: the result, or the failure it is answered. */
    def search(token: String,query: String,mode: SearchMode): Either[Failure,SearchResult] = {
      val call=Json.obj("jsonrpc"->s("2.0"),"id"->Json.fromInt(1),"method"->s("tools/call"),
        "params"->Json.obj("name"->s("search_sessions"),"arguments"->Json.obj("query"->s(query),"mode"->s(mode.toString.toLowerCase(java.util.Locale.ROOT)))))
      val request=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port/mcp")).header("Authorization",s"Bearer $token").header("Content-Type","application/json")
        .header("Accept","application/json, text/event-stream").POST(HttpRequest.BodyPublishers.ofString(call.noSpaces)).build()
      val response=Using.resource(HttpClient.newHttpClient())(_.send(request,HttpResponse.BodyHandlers.ofString()))
      assertEquals(response.statusCode,200,response.body)
      val result=Wire.parse(response.body).hcursor.downField("result")
      val text=Wire.parse(result.downField("content").downArray.get[String]("text").toOption.get)
      if(result.get[Boolean]("isError").toOption.get) Left(Wire.decode(Failure.codecJson,text))
      else Wire.decode(Result.codecJson,text) match {
        case Result.Search(found) => Right(found)
        case other => fail(s"a search answered ${other.getClass.getSimpleName}")
      }
    }
  }
  /** Chronicle's server from `file` on, through its own stages (`Main.served`: the wait for the database, the identity,
    * the graph, the archive's start, serving with its worker), under the cases' watch. The graph is the production one
    * but for: the logger, which keeps the lines; the worker's archive, which counts the lanes' claims; the embedder,
    * the server's own with the lanes' questions counted; and the lanes' pause after a failed job, the fixtures' short
    * one. `use` runs once the server listens and has logged its start; the server is stopped afterwards, and a server
    * that ends before it listens fails the case with what ended it. */
  def serving[A](file: ConfigFile)(use: Running => A): A = served(file,watch,true,ModelsTiming.production)(use)
  /** [[serving]] under another watch than the cases'. */
  def serving[A](file: ConfigFile,watched: EmbeddingIdentity.Watch)(use: Running => A): A = served(file,watched,true,ModelsTiming.production)(use)
  /** [[serving]] without workers, as `serve-standby` serves. */
  def standby[A](file: ConfigFile)(use: Running => A): A = served(file,watch,false,ModelsTiming.production)(use)
  /** [[serving]], with its workers or as `serve-standby`, whose Models view has the time `timing` in the place of the
    * production one (ModelsTiming.production): the minutes of a case's own clock. */
  def timed[A](file: ConfigFile,workersEnabled: Boolean,timing: ModelsTiming)(use: Running => A): A = served(file,watch,workersEnabled,timing)(use)
  private def served[A](file: ConfigFile,watched: EmbeddingIdentity.Watch,workersEnabled: Boolean,timing: ModelsTiming)(use: Running => A): A = {
    val logged=new ConcurrentLinkedQueue[String](); val claims=new AtomicInteger(0); val port=new AtomicInteger(0); val heldAnswers=new AtomicInteger(0)
    (for {
      listening <- Deferred[IO,Int]
      logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
        def flush(entry: Log.Entry): Unit = {
          val line=entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)),"","").map(_+_).mkString
          logged.add(line)
          if(line.startsWith("chronicle listening address=")) port.set(line.stripPrefix("chronicle listening address=").takeWhile(_!=' ').reverse.takeWhile(_.isDigit).reverse.toInt)
          // The line a serving server logs after its listening line and the lines of its start.
          if(line.startsWith("claim order mode=")) listening.complete(port.get).void.unsafeRunSync()
        }
      }))
      module=PostgresTestGraph.module.overriddenBy(new ModuleDef {
        make[logstage.IzLogger].fromValue(logger)
        make[ModelsTiming].fromValue(timing)
        make[Worker.FailureBackoff].fromValue(ModelFixtures.failureBackoff)
        make[Embedder].from { (http: ModelHttp,config: Config,identity: EmbeddingIdentity) => new AskedEmbedder(new OpenAIEmbedder(http,config,identity),heldAnswers): Embedder }
        make[WorkerArchive].from { (db: Database,config: Config,layout: RevisionLayoutPolicy) => WorkerArchive(new ForwardingArchive(new PostgresArchive(db.background,config,layout)) {
          override def claim(profiles: Set[String],scope: ClaimScope,lease: Int,large: LargeJobs): Option[Claim] = { claims.incrementAndGet(); super.claim(profiles,scope,lease,large) }
          override def claimInLane(profiles: Set[String],scope: ClaimScope,lease: Int,lane: ClaimLane): ClaimOutcome = { claims.incrementAndGet(); super.claimInLane(profiles,scope,lease,lane) }
        })}
      })
      server <- Main.served(file,workersEnabled,watched,module,PostgresTestGraph.activation).start
      listened <- IO.race(listening.get,server.join).timeout(bound).flatMap {
        case Left(listened) => IO.pure(listened)
        case Right(outcome) => IO.raiseError(new AssertionError(s"the server ended before it listened: $outcome; its lines: ${logged.asScala.mkString(" | ")}"))
      }.onError(_ => server.cancel)
      result <- IO.blocking(use(new Running(listened,logged,claims,heldAnswers))).guarantee(server.cancel)
    } yield result).unsafeRunSync()
  }

  /** Waits, at most the cases' bound, until `condition` holds; fails with `clue` otherwise. */
  def awaited(clue: => String)(condition: => Boolean): Unit = {
    val deadline=bound.fromNow
    while(!condition && deadline.hasTimeLeft()) Thread.sleep(25)
    assert(condition,clue)
  }
  /** A token of `owner` with the scope Read, minted through a browser session of the owner. */
  def readToken(db: Database,config: Config,owner: String): String = {
    val auth=new Auth(db,config)
    val (_,cookie)=Fixtures.signIn(auth,LoginRequest(owner,"synthetic"))
    auth.mutate(auth.browser(cookie),ClientEnvelope(UUID.randomUUID(),Operation.MintToken(s"identity-${UUID.randomUUID()}",List(Scope.Read)))).asInstanceOf[Result.Token].result.secret.get
  }
  /** A job as its row has it: state, attempts charged, error, failure stage. */
  def job(db: Database,id: UUID): (String,Int,Option[String],Option[String]) = db.transaction { c =>
    Sql.one(c,"SELECT state,attempts,error,failure_stage FROM ch_jobs WHERE id=?",id)(r => (r.getString(1),r.getInt(2),Option(r.getString(3)),Option(r.getString(4)))).get
  }
  /** Every job's row, whole. */
  def jobs(db: Database): List[String] = db.transaction(c => Sql.rows(c,"SELECT to_jsonb(j)::text FROM ch_jobs j ORDER BY j.id")(_.getString(1)))
  /** Every owner's target. */
  def targets(db: Database): List[String] = db.transaction(c => Sql.rows(c,"SELECT to_jsonb(t)::text FROM ch_owner_targets t ORDER BY t.owner")(_.getString(1)))
  /** The ledger's rows in their order: the manifest's id, how the server came by it, and whether the document has details. */
  def ledger(db: Database): List[(String,String,Boolean)] = db.transaction { c =>
    Sql.rows(c,"SELECT id,source,document FROM ch_embedding_manifests ORDER BY ordinal")(r =>
      (r.getString(1),r.getString(2),EmbeddingManifest.parse(r.getString(3)).details.nonEmpty))
  }
  /** Every stored vector, of what search serves and of every piece, read where the piece's space keeps it
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R5): in the row, of a space of the form
    * `piece`; of a space of the form `text` the vector of the piece's owner and text that its reference names. */
  def vectors(db: Database): List[String] = db.transaction { c =>
    val referred=TextVectorInvariant.registered(c).filter(TextVectorInvariant.established(c,_))
    def vector(alias: String): String = (s"$alias.embedding::text"::referred.map(PostgresAdapter.vectorText(_,alias))).mkString("coalesce(",",",")")
    Sql.rows(c,s"SELECT 'search:'||sc.id::text||${vector("sc")} FROM ch_search_chunks sc ORDER BY sc.id")(_.getString(1))++Sql.rows(c,s"SELECT 'chunk:'||ch.id::text||${vector("ch")} FROM ch_chunks ch ORDER BY ch.id")(_.getString(1))
  }
  /** The registered embedding spaces and profiles. */
  def registered(db: Database): (List[String],List[String]) = db.transaction { c =>
    (Sql.rows(c,"SELECT id FROM ch_embedding_spaces ORDER BY id")(_.getString(1)),Sql.rows(c,"SELECT profile FROM ch_index_profiles ORDER BY profile")(_.getString(1)))
  }
  /** The archive's start of another process than a case's server, on a pool of its own (one JVM holds one server, whose
    * runtime refuses a second service pool, so no command of `Main` runs beside it): a process built under `of` that
    * read the adoption saved last and whose embedding service answered the manifest of `of`. What it told of the
    * ledger. */
  def startedBeside(of: Config): List[String] = {
    val catalog=IndexProfileCatalog.current(of)
    Using.resource(new Database(of,catalog)) { db =>
      val saved=db.transaction(EmbeddingLedger.saved); val told=new ConcurrentLinkedQueue[String]()
      new PostgresLifecycle(db,of,EmbeddingResolution(saved,Adoption.decide(saved,Right(manifest(of))),ManifestSource.Reported),line => { told.add(line); () }).start(ArchiveDeclaration.of(of,catalog),_ => ())
      told.asScala.toList
    }
  }
  /** A database as the release before the ledger left it: no ledger table, and migration 037 not recorded. */
  def withoutLedger(db: Database): Unit = { db.transaction { c => Sql.exec(c,"DROP TABLE IF EXISTS ch_embedding_manifests"); Sql.exec(c,"DELETE FROM ch_schema_migrations WHERE version=37") }; () }
  /** What a start must leave as it is of an archive whose identity it keeps or adopts under the same id: the rows of
    * the profiles, the embedding spaces, the owners' targets, the generations and what each source has published, every
    * job's row, every stored vector, and the relation that is the vector index of the dimension. */
  def archived(db: Database): Map[String,List[String]] = db.transaction { c =>
    def rows(sql: String): List[String] = Sql.rows(c,sql)(_.getString(1))
    Map(
      "profiles" -> rows("SELECT to_jsonb(p)::text FROM ch_index_profiles p ORDER BY p.profile"),
      "spaces" -> rows("SELECT to_jsonb(s)::text FROM ch_embedding_spaces s ORDER BY s.id"),
      "targets" -> rows("SELECT to_jsonb(t)::text FROM ch_owner_targets t ORDER BY t.owner"),
      "generations" -> rows("SELECT to_jsonb(g)::text FROM ch_generations g ORDER BY g.id"),
      "published" -> rows("SELECT s.id::text||' '||coalesce(s.published::text,'none') FROM ch_sources s ORDER BY s.id"),
      "jobs" -> rows("SELECT to_jsonb(j)::text FROM ch_jobs j ORDER BY j.id"),
      "vector index" -> rows("SELECT r.relname||' '||r.oid::text||' '||r.relfilenode::text FROM pg_class r JOIN pg_namespace n ON n.oid=r.relnamespace WHERE r.relname LIKE 'ch\\_search\\_hnsw\\_d%' AND n.nspname=current_schema() ORDER BY r.relname"))++
      Map("vectors" -> (rows("SELECT 'search:'||id::text||embedding::text FROM ch_search_chunks ORDER BY id")++rows("SELECT 'chunk:'||id::text||embedding::text FROM ch_chunks ORDER BY id")))
  }
  /** A case on the suite's database, started with the fixture's configuration (its model endpoints the stub's, its
    * port chosen by the server) and emptied, with the stub. */
  def scenario(adjust: Config => Config)(run: (Config,PostgresStore,ProviderStub) => Unit): Unit =
    ProviderStub.resource.use { stub =>
      IO.blocking { val config=adjust(stub.configure(Fixtures.config().copy(listenPort=0))); PostgresAdapter.database(config)(store => run(config,store,stub)) }
    }.unsafeRunSync()
  /** [[scenario]] with the configured embedding space registered in `form`
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R26). */
  def scenario(form: SpaceForm,adjust: Config => Config)(run: (Config,PostgresStore,ProviderStub) => Unit): Unit =
    ProviderStub.resource.use { stub =>
      IO.blocking { val config=adjust(stub.configure(Fixtures.config().copy(listenPort=0))); PostgresAdapter.database(config,form)(store => run(config,store,stub)) }
    }.unsafeRunSync()
}
