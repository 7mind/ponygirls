package chronicle

import cats.effect.IO
import cats.effect.unsafe.implicits.global
import chronicle.api.*
import distage.*
import io.circe.Json
import izumi.logstage.api.Log
import java.net.URI
import java.net.http.{HttpClient,HttpRequest,HttpResponse,WebSocket}
import java.time.Instant
import java.util.UUID
import java.util.concurrent.{CompletableFuture,CompletionStage,ConcurrentLinkedQueue,CountDownLatch,LinkedBlockingQueue,Semaphore,TimeUnit}
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import org.http4s.{Http as _,HttpApp}
import org.http4s.client.Client
import ponygirls.retrieval.{ManifestEvent,ModelReadingsWriter,ModelRecorder,ModelsPlane}
import ponygirls.runtime.StartFailure
import scala.concurrent.duration.*
import scala.jdk.CollectionConverters.*
import scala.util.Using

/** What the cases of the mounted Models view share: a clock whose minutes a case moves, and a browser's requests. */
object ModelsMountCases extends munit.Assertions {
  /** The time of a case's Models view (ModelsTiming): a clock that stands until the case moves it a minute on, and a
    * wait to a minute boundary that ends when it does. The loop's two deadlines (its wait for the probe and its
    * stop, both `ModelReadingsWriter.ProbeDeadline` long) are waited for in real time; the clock stands thirty
    * seconds past a minute, so no wait to a boundary is of that length. One loop a clock. The clock's readings are
    * counted: the loop reads it while it makes a pass and not while it waits for its boundary, and the plane reads
    * it once for each answer that it begins, before it reads anything of the store. */
  final class Minutes(start: Instant) {
    require(start.getEpochSecond%60==30,"a case's clock stands thirty seconds past a minute")
    private val current=new AtomicReference(start)
    private val read=new AtomicInteger(0)
    private val (arrived,go)=(new Semaphore(0),new Semaphore(0))
    val timing: ModelsTiming = ModelsTiming(IO { read.incrementAndGet(); current.get },
      wait => if(wait==ModelReadingsWriter.ProbeDeadline || wait==ModelReadingsWriter.StopDeadline) IO.sleep(wait) else IO.interruptible { arrived.release(); go.acquire() },ModelReadingsWriter.ProbeDeadline,ModelsPlane.ReadDeadline)
    def now: Instant = current.get
    /** How often the view's clock was read so far. */
    def readings: Int = read.get
    /** The minute the clock is in. */
    def minute: Long = current.get.getEpochSecond/60
    /** Returns when the loop waits for its next minute boundary: what it had to write and settle is done. */
    def idle(): Unit = { assert(arrived.tryAcquire(IdentityCases.bound.toSeconds,TimeUnit.SECONDS),"the loop comes to wait for its next minute"); arrived.release() }
    /** Moves the clock a minute on while the loop waits for the boundary, and returns when the loop has made its pass
      * for the minute that ended (`minute - 1` afterwards) and waits again. */
    def pass(): Unit = {
      assert(arrived.tryAcquire(IdentityCases.bound.toSeconds,TimeUnit.SECONDS),"the loop waits for its minute boundary")
      current.updateAndGet(_.plusSeconds(60)); go.release(); idle()
    }
  }
  val start: Instant = Instant.parse("2026-12-06T10:00:30Z")
  /** An answer of the server: its status, its headers and its body. */
  final case class Answer(status: Int,headers: java.net.http.HttpHeaders,body: String) {
    def json: Json = Wire.parse(body)
    /** The code of a refusal's body. */
    def code: String = Wire.decode(Failure.codecJson,json).code
    def header(name: String): List[String] = headers.allValues(name).asScala.toList
  }
  def get(port: Int,path: String,headers: (String,String)*): Answer = asked(port,path,"GET",headers)
  def asked(port: Int,path: String,method: String,headers: Seq[(String,String)]): Answer = {
    val builder=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:$port$path")).method(method,HttpRequest.BodyPublishers.noBody())
    val structured=path=="/api/versions" || path.startsWith("/api/models/")
    if(structured) builder.header("Accept",UebaClient.media)
    val request=headers.foldLeft(builder)((builder,header) => builder.header(header._1,header._2)).build()
    val handler=if(structured) UebaClient.handler(path,method) else HttpResponse.BodyHandlers.ofString()
    val response=Using.resource(HttpClient.newHttpClient())(_.send(request,handler))
    Answer(response.statusCode,response.headers,response.body)
  }
  /** A port that was free a moment ago, for a server whose configured origin must name the port it listens on. */
  def freePort(): Int = TestPorts.free()
  /** Runs `body` while another transaction holds `tables` against every reader, and answers what it answered. */
  def locked[A](db: Database,tables: String)(body: => A): A = {
    val (taken,release)=(new CountDownLatch(1),new CountDownLatch(1))
    val (_,holder)=UploadHooks.started("models-mount-lock")(db.transaction { c => Sql.exec(c,s"LOCK TABLE $tables IN ACCESS EXCLUSIVE MODE"); taken.countDown(); release.await(90,TimeUnit.SECONDS); () })
    try { assert(taken.await(30,TimeUnit.SECONDS),"the tables are locked"); body } finally { release.countDown(); holder.get(30,TimeUnit.SECONDS) }
  }
  /** The statements of the database that wait now for a lock of one of `tables`. */
  def waiters(db: Database,tables: List[String]): Int = db.transaction(c => Sql.one(c,s"""SELECT count(*) FROM pg_locks WHERE NOT granted AND locktype='relation'
    AND database=(SELECT oid FROM pg_database WHERE datname=current_database()) AND relation IN (${tables.map(table => s"to_regclass('$table')::oid").mkString(",")})""")(_.getInt(1)).get)
  /** A browser's socket of the session `secret` on the server at `port`, as the dashboard opens it: a request is
    * answered by the envelope of its id, and the server's pings are answered. */
  final class BrowserSocket(port: Int,config: Config,secret: String) extends AutoCloseable {
    private val inbox=new LinkedBlockingQueue[ServerEnvelope]()
    private val client=HttpClient.newHttpClient()
    private def send(socket: WebSocket,envelope: ClientEnvelope): Unit = synchronized { UebaClient.send(socket,envelope).get(30,TimeUnit.SECONDS); () }
    private val socket=client.newWebSocketBuilder().header("Origin",config.allowedOrigin).header("Cookie",s"${config.sessionCookieName}=$secret").buildAsync(URI.create(s"ws://127.0.0.1:$port/api/ws"),new UebaClient.Listener {
      def message(socket: WebSocket,envelope: ServerEnvelope,bytes: Array[Byte]): Unit = envelope.result match {
        case Result.Ping(nonce) => send(socket,ClientEnvelope(envelope.requestId,Operation.Pong(nonce)))
        case _ => inbox.offer(envelope)
      }
    }).get(30,TimeUnit.SECONDS)
    def request(operation: Operation): Result = {
      val id=UUID.randomUUID()
      send(socket,ClientEnvelope(id,operation))
      val answer=Option(inbox.poll(IdentityCases.bound.toSeconds,TimeUnit.SECONDS)).getOrElse(fail("the socket answers a request"))
      assertEquals(answer.requestId,id)
      answer.result
    }
    def close(): Unit = { socket.abort(); client.close() }
  }
  /** One MCP test of the session's user, asked as the dashboard asks it and so through the server's own dispatch (the
    * socket's requests, the runs, the graph's model client and its tools): started with `prompt` and read until it
    * is over. Its last snapshot. */
  def mcpTest(port: Int,config: Config,secret: String,prompt: String): McpTestSnapshot = Using.resource(new BrowserSocket(port,config,secret)) { socket =>
    assert(socket.request(Operation.Hello(List(Wire.versions.current))).isInstanceOf[Result.Hello])
    val instance=socket.request(Operation.McpTestTools()) match {
      case Result.McpTestTools(catalog) => catalog.instanceId
      case other => fail(s"the tools of an MCP test were expected: $other")
    }
    val run=UUID.randomUUID()
    def over(answer: Result): Option[McpTestSnapshot] = answer match {
      case Result.McpTestRun(snapshot) => Option.when(snapshot.state!=McpTestState.Queued && snapshot.state!=McpTestState.Running)(snapshot)
      // The run changed while its reader was checked: it is read again.
      case Result.Error(failure) if failure.code=="mcp-run-changed" => None
      case other => fail(s"a snapshot of the MCP test was expected: $other")
    }
    var last=over(socket.request(Operation.StartMcpTest(instance,run,prompt)))
    val deadline=IdentityCases.bound.fromNow
    while(last.isEmpty && deadline.hasTimeLeft()) { Thread.sleep(25); last=over(socket.request(Operation.ReadMcpTest(instance,run,0L,1))) }
    last.getOrElse(fail("the MCP test comes to its end"))
  }
  /** The rows of the minutes' table, by minute and series, whatever their writer. */
  def stored(db: Database): Set[(Long,String)] = db.transaction(c => Sql.rows(c,"SELECT minute,series FROM ch_model_minutes")(r => (r.getLong(1),r.getString(2)))).toSet
  def writers(db: Database): Int = db.transaction(c => Sql.one(c,"SELECT count(DISTINCT writer) FROM ch_model_minutes")(_.getInt(1)).get)
}

/** What a case asks of the production graph: the MCP test model's client, the process's recorder, the mount and the time
  * its Models view is wired with. */
final class ModelsMountGraph(val model: McpTestModel,val recorder: ModelRecorder,val mount: ModelsMount,val timing: ModelsTiming)

/** The mounted Models view of a Chronicle server on PostgreSQL
  * (docs/drafts/20261205-0030-embedding-models/v3-chronicle-mounting-plan.md, P9 to P13; its S1, S3, S5 and S7): the
  * loop and the route of a server through its own stages (`Main.served`), against the loopback model stub, under a
  * clock whose minutes the case moves. */
final class ModelsMountTest extends munit.FunSuite {
  override val munitTimeout=3.minutes
  import ArchiveStateFixtures.claim
  import EmbeddingSpaceSearchCases.near
  import IdentityCases.{awaited,declaredFile,timed}
  import ModelsMountCases.*
  import WindowReuseFixtures.{message,request}
  /** A case on the suite's database with the model stub; the server listens on the port its configured origin names,
    * so that a browser's request has the `Host` the account boundary asks for. */
  private def scenario(run: (Config,PostgresStore,ProviderStub) => Unit): Unit = IdentityCases.scenario { config =>
    val port=freePort()
    config.copy(listenPort=port,allowedOrigin=s"http://127.0.0.1:$port")
  }(run)
  /** The cookie of a new browser session of the user `a`. */
  private def session(store: PostgresStore,config: Config): (String,String) = "Cookie" -> s"${config.sessionCookieName}=${secret(store,config)}"
  /** The secret of a new browser session of the user `a`. */
  private def secret(store: PostgresStore,config: Config): String = Fixtures.signIn(new Auth(store.db,config),LoginRequest("a","synthetic"))._2
  private val summaryPath=ModelsPlane.Root
  private def history(range: String): String = s"${ModelsPlane.Root}/history/$range"
  private def entry(history: Json,role: String,purpose: String): Json =
    history.hcursor.get[List[Json]]("calls").toOption.get.find(calls => calls.hcursor.get[String]("role").contains(role) && calls.hcursor.get[String]("purpose").contains(purpose))
      .getOrElse(fail(s"no calls of $role/$purpose in ${history.noSpaces}"))
  private def total(entry: Json,member: String): Long = entry.hcursor.downField("range").get[Long](member).fold(error => fail(s"$member: $error in ${entry.noSpaces}"),identity)
  private def time(minute: Long): String = Instant.ofEpochSecond(minute*60).toString
  /** A session of `owner` of `pieces` messages, published by the store's port under the profile of its process. */
  private def published(s: ContractStore,owner: String,pieces: Int): UUID = {
    val receipt=s.archive.ingest(owner,request((0 until pieces).toList.map(index => message(s"m$index",index,s"message $index about the topic"))))
    val taken=claim(s,owner)
    assert(s.archive.publish(taken,Fragments.split(taken.messages.decoded).map(chunk => IndexedChunk(chunk.copy(sessionId=taken.sessionId),near))))
    receipt.sessionId
  }

  test("S1: a session that the worker annotates and embeds, a search by meaning and an MCP test are, a minute later, completed calls of the four pairs in the history, with their sizes and tokens; the summary has both models and the index in pieces") { scenario { (config,store,stub) =>
    stub.usage=Some(Json.obj("prompt_tokens"->Json.fromInt(11),"completion_tokens"->Json.fromInt(7)))
    // A request with tools is the MCP test's: its model answers it at once, in words. Every other one is the annotator's.
    stub.chatReply = body => Option.when(Wire.parse(body).hcursor.downField("tools").succeeded)(McpTestFixtures.finalReply("synthetic response").noSpaces)
    val minutes=new Minutes(start)
    timed(declaredFile(config),true,minutes.timing) { running =>
      val receipt=store.postgres.ingest("a",Fixtures.snapshot())
      awaited(s"the job is indexed: ${IdentityCases.job(store.db,receipt.jobId)}")(IdentityCases.job(store.db,receipt.jobId)._1=="Complete")
      assert(running.search(IdentityCases.readToken(store.db,config,"a"),"synthetic",SearchMode.Semantic).isRight)
      val tested=mcpTest(running.port,config,secret(store,config),"synthetic request")
      assertEquals((tested.state,tested.failure),(McpTestState.Complete,None),tested.toString)
      minutes.pass()
      val cookie=session(store,config)
      val recorded=minutes.minute-1
      val past=get(running.port,history("1h"),cookie)
      assertEquals(past.status,200,past.body)
      val annotation=entry(past.json,"annotation","annotation"); val documents=entry(past.json,"embedding","documents"); val queries=entry(past.json,"embedding","queries")
      // Every answer of the stub reports 11 tokens of the prompt, and one of the annotation model 7 of its completion.
      List(annotation,documents,queries).foreach { calls =>
        assert(total(calls,"completed")>=1L,calls.noSpaces)
        assertEquals(calls.hcursor.downField("range").downField("failed").focus,Some(Json.obj()),calls.noSpaces)
        assertEquals((total(calls,"inputTokens"),total(calls,"usageCalls")),(11L*total(calls,"completed"),total(calls,"completed")),calls.noSpaces)
        assertEquals(calls.hcursor.downField("range").downField("total").get[Long]("count").toOption,Some(total(calls,"completed")),calls.noSpaces)
      }
      assertEquals(total(annotation,"outputTokens"),7L*total(annotation,"completed"))
      // The MCP test was one request of its model, whose reply was taken: the fourth pair, with that reply's tokens.
      val tests=entry(past.json,"annotation","mcp-test")
      assertEquals((total(tests,"completed"),tests.hcursor.downField("range").downField("failed").focus,total(tests,"inputTokens"),total(tests,"outputTokens"),total(tests,"usageCalls"),
        tests.hcursor.downField("range").downField("total").get[Long]("count").toOption),(1L,Some(Json.obj()),11L,7L,1L,Some(1L)),tests.noSpaces)
      val pieces=store.db.transaction(c => GenerationRows.pieceCount(c,Sql.one(c,"SELECT published FROM ch_sources WHERE id=?",receipt.sessionId)(_.getObject(1,classOf[UUID])).get)).toLong
      assert(pieces>=1L)
      assertEquals(total(documents,"texts"),pieces,"one input a piece")
      assert(total(documents,"bytes")>total(documents,"texts")*config.embedding.documentPrefix.length,documents.noSpaces)
      assertEquals((total(queries,"completed"),total(queries,"texts"),total(queries,"bytes")),(1L,1L,(config.embedding.queryPrefix+"synthetic").length.toLong))
      // The calls are of the minute that ended, the last but one point of the hour; the index was read with them.
      assertEquals((past.json.hcursor.get[String]("from").toOption,past.json.hcursor.get[String]("until").toOption),(Some(time(minutes.minute-59)),Some(time(minutes.minute+1))))
      assertEquals(past.json.hcursor.get[List[Int]]("covered").toOption.map(_.takeRight(2)),Some(List(1,0)))
      List("sources" -> pieces,"embedded" -> pieces,"pending" -> 0L,"failed" -> 0L).foreach { (member,expected) =>
        assertEquals(past.json.hcursor.downField("index").get[List[Option[Long]]](member).toOption.map(_.takeRight(2)),Some(List(Some(expected),None)),member)
      }
      val summary=get(running.port,summaryPath,cookie)
      assertEquals(summary.status,200,summary.body)
      val space=EmbeddingSpaceDescriptor.from(config.embedding)
      assertEquals(summary.json.hcursor.get[String]("at").toOption,Some(minutes.now.toString))
      val embedding=summary.json.hcursor.downField("embedding")
      assertEquals((embedding.downField("manifest").get[String]("id").toOption,embedding.downField("manifest").get[String]("model").toOption,embedding.get[String]("source").toOption,
        embedding.downField("identity").get[String]("state").toOption,embedding.downField("adopted").get[String]("id").toOption,embedding.downField("rebuilding").focus),
        (Some(space.id),Some(config.embedding.model),Some("declared"),Some("declared"),Some(space.id),None))
      assertEquals(summary.json.hcursor.downField("annotation").focus,Some(Json.obj("model"->Json.fromString(config.annotation.model),"revision"->Json.fromString(config.annotation.revision),
        "policy"->Json.fromString(config.annotation.requestPolicy.identity))))
      assertEquals(summary.json.hcursor.downField("index").focus,Some(Json.obj("minute"->Json.fromString(time(recorded)),"sources"->Json.fromLong(pieces),"embedded"->Json.fromLong(pieces),
        "pending"->Json.fromLong(0L),"failed"->Json.fromLong(0L))))
      // Nothing of the archive is in an answer: no session and no owner's name beyond the fixed words.
      List(past,summary).foreach(answer => assert(!answer.body.contains(receipt.sessionId.toString) && !answer.body.contains(config.embedding.endpoint) && !answer.body.contains(config.annotation.credentialFile),answer.body))
    }
  }}

  test("S3: the route answers a signed-in browser and nobody else: nobody and a forged cookie are unauthorized with every table of the readings held; an issued token is forbidden, alone and beside a cookie; a query, another path, a failing store and a stored row that fails its read are answered in this server's words; a session that ends while the readings are read is unauthorized; no answer sets a cookie") { scenario { (config,store,_) =>
    val minutes=new Minutes(start)
    timed(declaredFile(config),false,minutes.timing) { running =>
      val cookie=session(store,config)
      val token="Authorization" -> s"Bearer ${IdentityCases.readToken(store.db,config,"a")}"
      def ask(path: String,headers: (String,String)*): Answer = get(running.port,path,headers*)
      val old=HttpRequest.newBuilder(URI.create(s"http://127.0.0.1:${running.port}$summaryPath")).header(cookie._1,cookie._2).GET().build()
      val legacy=Using.resource(HttpClient.newHttpClient())(_.send(old,HttpResponse.BodyHandlers.ofByteArray()))
      assertEquals((legacy.statusCode(),legacy.body().length,legacy.headers().firstValue("Cache-Control").orElse("")),(406,0,"no-store"))
      def answered(answer: Answer,status: Int,code: String): Unit = {
        assertEquals((answer.status,answer.code),(status,code),answer.body)
        assertEquals((answer.header("Set-Cookie"),answer.header("Cache-Control")),(Nil,List("no-store")),answer.body)
      }
      (summaryPath::List("1h","24h","7d","30d").map(history)).foreach { path =>
        val answer=ask(path,cookie)
        assertEquals((answer.status,answer.json.hcursor.get[Int]("version").toOption),(200,Some(1)),path)
        assertEquals((answer.header("Set-Cookie"),answer.header("Cache-Control"),answer.header("Content-Type")),(Nil,List("no-store"),List(UebaClient.media)),path)
      }
      // Refused before anything of the readings is read: each answer comes while no reader gets at their tables,
      // and the store is not asked for it. A read of a held table waits for it until its statement's time has run
      // out, and every read of an answer follows the plane's reading of its clock: so, while a refused request is
      // answered, no statement waits for a held table, and the clock, which the loop leaves alone until its minute
      // ends, is not read.
      val held=List("ch_model_minutes","ch_model_hours","ch_model_adoptions","ch_embedding_manifests")
      minutes.idle()
      locked(store.db,held.mkString(",")) {
        def unread(request: => Answer): Answer = {
          val begun=minutes.readings
          val pending=CompletableFuture.supplyAsync[Answer](() => request)
          while(!pending.isDone) { assertEquals(waiters(store.db,held),0,"a statement waits for a held table while a refused request is answered"); Thread.sleep(5) }
          assertEquals(minutes.readings,begun,"the view began an answer to a refused request")
          pending.get(30,TimeUnit.SECONDS)
        }
        List(summaryPath,history("1h"),s"${ModelsPlane.Root}/no-such-resource").foreach { path =>
          answered(unread(ask(path)),401,"unauthorized")
          answered(unread(ask(path,"Cookie" -> s"${config.sessionCookieName}=forged")),401,"unauthorized")
          answered(unread(ask(path,token)),403,"forbidden")
          answered(unread(ask(path,cookie,token)),403,"forbidden")
        }
        answered(unread(ask(summaryPath,cookie,"Origin" -> "http://another.example")),403,"forbidden")
      }
      // A signed-in browser's other requests under the path.
      answered(ask(summaryPath+"?range=1h",cookie),400,"invalid")
      List(s"${ModelsPlane.Root}/no-such-resource",history("2h"),"/api/models/v2").foreach(path => answered(ask(path,cookie),404,"not-found"))
      answered(asked(running.port,summaryPath,"POST",List(cookie)),404,"not-found")
      // A store that fails: 503 with Retry-After, and the answer again once it does not.
      store.db.transaction { c => Sql.exec(c,"ALTER TABLE ch_model_adoptions RENAME TO ch_model_adoptions_away"); () }
      val failing=try ask(summaryPath,cookie) finally { store.db.transaction { c => Sql.exec(c,"ALTER TABLE ch_model_adoptions_away RENAME TO ch_model_adoptions"); () } }
      answered(failing,503,"unavailable")
      assertEquals(failing.header("Retry-After"),List(Http.unavailableRetryAfterSeconds.toString))
      assertEquals(ask(summaryPath,cookie).status,200)
      // A row that the readings' store did not write, beside the rows of a minute: 500, and one fixed line in the log.
      minutes.pass()
      store.db.transaction { c => Sql.exec(c,"INSERT INTO ch_model_minutes SELECT namespace,minute,writer,'no/such/series',1,0,'{}'::bigint[] FROM ch_model_minutes LIMIT 1"); () }
      val planted=try ask(history("1h"),cookie) finally { store.db.transaction { c => Sql.exec(c,"DELETE FROM ch_model_minutes WHERE series='no/such/series'"); () } }
      assertEquals((planted.status,planted.header("Set-Cookie"),planted.header("Cache-Control")),(500,Nil,List("no-store")),planted.body)
      assert(running.lines.contains("models plane: a stored row failed its read"),running.lines.mkString(" | "))
      assert(!planted.body.contains("no/such/series"),planted.body)
      // A session that ends while the readings are read: the refusal replaces the answer.
      val auth=new Auth(store.db,config)
      val ending=Fixtures.signIn(auth,LoginRequest("a","synthetic"))._2
      def waiting: Int = store.db.transaction(c => Sql.one(c,"SELECT count(*) FROM pg_stat_activity WHERE datname=current_database() AND wait_event_type='Lock'")(_.getInt(1)).get)
      val read=locked(store.db,"ch_model_adoptions") {
        val pending=CompletableFuture.supplyAsync[Answer](() => ask(summaryPath,"Cookie" -> s"${config.sessionCookieName}=$ending"))
        awaited("the answer's read waits for the readings")(waiting>0)
        auth.logout(auth.browser(ending))
        pending
      }
      answered(read.get(30,TimeUnit.SECONDS),401,"unauthorized")
      assertEquals(ask(summaryPath,cookie).status,200,"another session of the user reads on")
    }
  }}

  test("S5: the index is answered from the process's first minute on, in pieces; a probe that does not answer in time leaves its minute without a reading of the index and the loop goes on; a stop stores the minute in progress; a start that fails writes nothing; a start under another manifest answers no index until its first minute and keeps the earlier model's count; each process writes under a writer of its own") { scenario { (config,store,_) =>
    published(store,"a",2)
    val cookie=session(store,config)
    val index=List("index/sources","index/embedded","index/pending","index/failed")
    def state(of: Json): Option[Json] = of.hcursor.downField("index").focus
    def counted(minute: Long,sources: Long,embedded: Long,pending: Long,failed: Long): Option[Json] =
      Some(Json.obj("minute"->Json.fromString(time(minute)),"sources"->Json.fromLong(sources),"embedded"->Json.fromLong(embedded),"pending"->Json.fromLong(pending),"failed"->Json.fromLong(failed)))
    val minutes=new Minutes(start)
    timed(declaredFile(config),false,minutes.timing) { running =>
      def summary: Json = { val answer=get(running.port,summaryPath,cookie); assertEquals(answer.status,200,answer.body); answer.json }
      minutes.idle()
      assertEquals((state(summary),stored(store.db)),(Some(Json.Null),Set.empty[(Long,String)]),"before the process's first minute")
      minutes.pass()
      val first=minutes.minute-1
      assertEquals(state(summary),counted(first,2L,2L,0L,0L))
      assertEquals(stored(store.db),(("recorder/minute"::index).map(first -> _)).toSet)
      // The probe's statement waits for a table that another transaction holds: its minute has no reading of the index.
      locked(store.db,"ch_sources")(minutes.pass())
      val late=minutes.minute-1
      assertEquals(stored(store.db).filter(_._1==late),Set(late -> "recorder/minute"))
      assert(running.lines.exists(line => line=="model readings: index probe late" || line.startsWith("model readings: index probe failed code=")),running.lines.mkString(" | "))
      assertEquals(state(summary),counted(first,2L,2L,0L,0L),"the last reading of the index stays")
      minutes.pass()
      assertEquals(stored(store.db).filter(_._1==minutes.minute-1),(("recorder/minute"::index).map(minutes.minute-1 -> _)).toSet,"the loop goes on")
      assertEquals(state(summary),counted(minutes.minute-1,2L,2L,0L,0L))
    }
    // The server stopped in order: the minute that was in progress is stored, without a reading of the index.
    assertEquals(stored(store.db).filter(_._1==minutes.minute),Set(minutes.minute -> "recorder/minute"))
    assertEquals(writers(store.db),1)
    val before=stored(store.db)
    // A start that is refused in its first phase (the registered embedding space is not the one the profile states).
    val space=EmbeddingSpaceDescriptor.from(config.embedding).id
    val descriptor=store.db.transaction(c => Sql.one(c,"SELECT descriptor::text FROM ch_embedding_spaces WHERE id=?",space)(_.getString(1)).get)
    store.db.transaction { c => Sql.exec(c,"UPDATE ch_embedding_spaces SET descriptor='{}'::jsonb WHERE id=?",space); () }
    try {
      val refused=intercept[AssertionError](timed(declaredFile(config),false,new Minutes(minutes.now).timing)(_ => fail("a server whose start is refused does not serve")))
      assert(refused.getMessage.contains("the server ended before it listened"),refused.getMessage)
    } finally { store.db.transaction { c => Sql.exec(c,"UPDATE ch_embedding_spaces SET descriptor=?::jsonb WHERE id=?",descriptor,space); () } }
    assertEquals((stored(store.db),writers(store.db)),(before,1),"a failed start wrote nothing")
    // Another process starts under another embedding space: it adopts its manifest, and the published session is to
    // be embedded again.
    val revised=IdentityCases.revised(config,"space-2")
    val later=new Minutes(minutes.now)
    timed(declaredFile(revised),false,later.timing) { running =>
      def summary: Json = { val answer=get(running.port,summaryPath,cookie); assertEquals(answer.status,200,answer.body); answer.json }
      later.idle()
      val begun=summary
      val embedding=begun.hcursor.downField("embedding")
      val changed=EmbeddingSpaceDescriptor.from(revised.embedding).id
      assertEquals((state(begun),embedding.downField("manifest").get[String]("id").toOption,embedding.downField("adopted").get[String]("id").toOption,embedding.get[Boolean]("rebuilding").toOption),
        (Some(Json.Null),Some(changed),Some(changed),Some(true)),begun.noSpaces)
      val earlier=embedding.downField("earlier").downArray
      assertEquals((earlier.downField("manifest").get[String]("id").toOption,earlier.get[Long]("embedded").toOption,earlier.get[String]("at").toOption),(Some(space),Some(2L),Some(time(minutes.minute-1))),begun.noSpaces)
      later.pass()
      val read=summary
      assertEquals(state(read),counted(later.minute-1,2L,0L,2L,0L))
      assertEquals(read.hcursor.downField("embedding").downField("earlier").downArray.get[Long]("embedded").toOption,Some(2L),"the earlier model's count is kept")
    }
    assertEquals(writers(store.db),2,"each process under a writer of its own")
  }}

  test("S5 with a reported identity that is held: while the embedding service reports another manifest than the bound one, without a restart, the summary has the hold and no notice of a rebuild, though the sessions are still pending under the process's profile; before the hold and once the service reports the bound manifest again the notice is there") { scenario { (config,store,stub) =>
    published(store,"a",2)
    val cookie=session(store,config)
    // The process starts under another embedding space than the session is published under, which its service
    // reports: it adopts that manifest, and the session is to be embedded again. No worker embeds it.
    val bound=IdentityCases.manifest(IdentityCases.revised(config,"space-2")); val other=IdentityCases.manifest(IdentityCases.revised(config,"space-3"))
    stub.serve(bound)
    val minutes=new Minutes(start)
    timed(IdentityCases.reportedFile(config,stub),false,minutes.timing) { running =>
      /** Of a summary: the identity's state, the manifest it says the service reports, and the notice of a rebuild. */
      def shown: (Option[String],Option[String],Option[Json]) = {
        val answer=get(running.port,summaryPath,cookie); assertEquals(answer.status,200,answer.body)
        val embedding=answer.json.hcursor.downField("embedding")
        assertEquals((embedding.downField("manifest").get[String]("id").toOption,embedding.get[String]("source").toOption),(Some(bound.id),Some("reported")),answer.body)
        (embedding.downField("identity").get[String]("state").toOption,embedding.downField("identity").downField("reported").get[String]("id").toOption,embedding.downField("rebuilding").focus)
      }
      /** The pieces that the minute before the clock's has as pending and as embedded in the stored history. */
      def pending: (Option[Long],Option[Long]) = {
        val past=get(running.port,history("1h"),cookie); assertEquals(past.status,200,past.body)
        def last(member: String): Option[Long] = past.json.hcursor.downField("index").get[List[Option[Long]]](member).toOption.flatMap(_.takeRight(2).head)
        (last("pending"),last("embedded"))
      }
      minutes.pass()
      assertEquals((shown,pending),((Some("verified"),None,Some(Json.True)),(Some(2L),Some(0L))),"before the hold")
      stub.serve(other)
      awaited("the binding learns that its service reports another manifest")(running.lines.contains(ManifestEvent.Changed(bound.id,other).line))
      assertEquals(shown,(Some("changed"),Some(other.id),None),"the hold, and no notice of a rebuild")
      // The sessions are as pending as they were: the minute that follows reads them so.
      minutes.pass()
      assertEquals((shown,pending),((Some("changed"),Some(other.id),None),(Some(2L),Some(0L))),"a minute into the hold")
      stub.serve(bound)
      awaited("the binding verifies the bound manifest again")(running.lines.contains(ManifestEvent.Restored(bound.id).line))
      assertEquals(shown,(Some("verified"),None,Some(Json.True)),"the hold over")
    }
  }}

  test("S2 through the server: an MCP test whose model answers its second round with the tool call id of its first again fails `model-output`, as it did; a minute later the history has one completed call of annotation/mcp-test and one failed under `model-output`, with the tokens of the first reply alone") { scenario { (config,store,stub) =>
    stub.usage=Some(Json.obj("prompt_tokens"->Json.fromInt(11),"completion_tokens"->Json.fromInt(7)))
    // Every reply of the model asks for one search under the same id, and reports its usage: the first is a reply
    // that the run takes, whose search it makes; the second, given the search's result, uses that id again.
    stub.chatReply = _ => Some(McpTestFixtures.toolReply(List(("call-1","search_sessions",Json.obj("query"->Json.fromString("synthetic"),"mode"->Json.fromString("lexical"),"limit"->Json.fromInt(1)))),None).noSpaces)
    val minutes=new Minutes(start)
    timed(declaredFile(config),false,minutes.timing) { running =>
      val ended=mcpTest(running.port,config,secret(store,config),"synthetic request")
      assertEquals((ended.state,ended.failure.map(_.code)),(McpTestState.Failed,Some("model-output")),ended.toString)
      assertEquals(stub.chatCalls.get,2,"the model was asked for two rounds")
      minutes.pass()
      val past=get(running.port,history("1h"),session(store,config))
      assertEquals(past.status,200,past.body)
      val calls=entry(past.json,"annotation","mcp-test")
      assertEquals((total(calls,"completed"),calls.hcursor.downField("range").downField("failed").focus,total(calls,"inputTokens"),total(calls,"outputTokens"),total(calls,"usageCalls")),
        (1L,Some(Json.obj("model-output"->Json.fromLong(1L))),11L,7L,1L),calls.noSpaces)
    }
  }}

  /** The production graph on the suite's database, its own lifecycle's start made, with `overrides` and a log that
    * keeps its lines. */
  private def graph[A: Tag](config: Config,db: Database,overrides: Module,lines: ConcurrentLinkedQueue[String])(use: A => IO[Unit]): Unit = {
    val logger=logstage.IzLogger(Log.Level.Info,List(new izumi.logstage.api.logger.LogSink {
      def flush(entry: Log.Entry): Unit = { lines.add(entry.message.template.parts.zipAll(entry.message.args.map(arg => String.valueOf(arg.value)),"","").map(_+_).mkString); () }
    }))
    val module=PostgresTestGraph.module.overriddenBy(new ModuleDef {
      make[Config].fromValue(config); make[EmbeddingIdentity].fromValue(ModelFixtures.declared(config,db))
      make[Client[IO]].fromValue(Client.fromHttpApp[IO](HttpApp.notFound[IO]))
      make[logstage.IzLogger].fromValue(logger)
    }).overriddenBy(overrides)
    PostgresTestGraph.produce[A](module).use(use).unsafeRunSync()
  }
  test("a process whose archive's start has not succeeded has no Models view to hold: `serve` is refused in its stage `models` before it listens, and nothing is written") { PostgresAdapter.database(Fixtures.config().copy(listenPort=0)) { store =>
    val lines=new ConcurrentLinkedQueue[String]()
    graph[RuntimeServices](store.config,store.db,new ModuleDef {},lines) { services =>
      Main.serve(store.config,services,false).attempt.timeout(30.seconds).map { ended =>
        val failure=ended.fold(identity,never => fail(s"a server without a start served: $never"))
        val (stage,_,cause)=StartFailure.unstage(failure)
        assertEquals((stage,cause),("models",DomainError("internal","the Models view is asked for before the archive's start of this process has succeeded")))
        assert(Main.failureLine(failure).startsWith("chronicle failure stage=models code=internal "),Main.failureLine(failure))
      }
    }
    assert(!lines.asScala.exists(_.startsWith("chronicle listening")),lines.asScala.mkString(" | "))
    assertEquals(stored(store.db),Set.empty[(Long,String)])
  }}
  test("S7: a server whose wiring has no Models view answers a request under the path as any path it does not have, starts no loop and says so in its log once") { PostgresAdapter.database { val port=freePort(); Fixtures.config().copy(listenPort=port,allowedOrigin=s"http://127.0.0.1:$port") } { store =>
    val (config,lines)=(store.config,new ConcurrentLinkedQueue[String]())
    val cookie=session(store,config)
    val absent=new ModuleDef { make[ModelsMount].fromValue(ModelsMount.Absent("this storage keeps no readings of the models")) }
    graph[RuntimeServices](config,store.db,absent,lines) { services =>
      Main.start(services.lifecycle,services.declaration,_ => (),StoreUnits.Repeats.production) *> Main.serve(config,services,false).start.flatMap { server =>
        IO.blocking {
          awaited("the server listens")(lines.asScala.exists(_.startsWith("claim order ")))
          List(summaryPath,history("1h")).foreach { path =>
            val answer=get(config.listenPort,path,cookie)
            assertEquals((answer.status,answer.body),(404,get(config.listenPort,"/api/no-such-path",cookie).body),path)
          }
          assertEquals(get(config.listenPort,"/api/versions").status,200)
        }.guarantee(server.cancel)
      }
    }
    assertEquals(lines.asScala.toList.filter(_.contains("models view")),List("chronicle models view absent: this storage keeps no readings of the models"))
    assertEquals(stored(store.db),Set.empty[(Long,String)])
  }}

  test("the graph on PostgreSQL mounts the view, and its model clients tell the one recorder that the view's loop drains: a completed MCP test call is of the pair annotation/mcp-test, with its tokens") { PostgresAdapter.database(Fixtures.config()) { store =>
    val reply=McpTestFixtures.finalReply("synthetic response").mapObject(_.add("usage",Json.obj("prompt_tokens"->Json.fromInt(11),"completion_tokens"->Json.fromInt(7))))
    val answering=new ModuleDef {
      make[Client[IO]].fromValue(Client.fromHttpApp[IO](cats.data.Kleisli(_ => IO.pure(org.http4s.Response[IO](org.http4s.Status.Ok).withEntity(reply.noSpaces)))))
      make[ModelsMountGraph]
    }
    val asked=Vector(Json.obj("role"->Json.fromString("system"),"content"->Json.fromString(McpToolModelCodec.system)),Json.obj("role"->Json.fromString("user"),"content"->Json.fromString("synthetic request")))
    graph[ModelsMountGraph](store.config,store.db,answering,new ConcurrentLinkedQueue[String]()) { wired =>
      wired.model.complete("a",wired.model.request(asked,McpTestFixtures.definitions),McpTestFixtures.definitions,Set.empty).map { answered =>
        assertEquals(answered.response,Some("synthetic response"))
        val held=wired.recorder.drain().readings.map(reading => reading.series.name -> reading.value).toMap
        assertEquals(List("completed","input_tokens","output_tokens","usage_calls").map(measure => held.get(s"annotation/mcp-test/$measure")),List(Some(1L),Some(11L),Some(7L),Some(1L)))
        assert(wired.mount.isInstanceOf[ModelsMount.Mounted],wired.mount.toString)
        assert(wired.timing eq ModelsTiming.production)
      }
    }
  }}
}
