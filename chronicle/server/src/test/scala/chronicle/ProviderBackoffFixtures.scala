package chronicle

import cats.effect.{IO,Resource}
import cats.effect.unsafe.implicits.global
import com.comcast.ip4s.*
import io.circe.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import org.http4s.{HttpApp,Response,Status}
import org.http4s.ember.server.EmberServerBuilder

/** A model provider on loopback for the provider back-off cases: `/chat` and `/embedding` answer the status their script
  * gives for the call's number (1-based, per path); a 200 carries a valid answer (an annotation covering the request's
  * fragments as one Problem part, or one vector per input), any other status the body `{}`. `partial`: that 200 answer of
  * `/chat` stops at the request's middle fragment boundary (a kept answer under annotation continuations); `stall`: the
  * call is answered after `stallFor` (beyond the client's deadline); `beforeChat` runs before a `/chat` call is answered.
  *
  * As an embedding service that reports its identity (the cases of the embedding identity): `/manifest` answers the text
  * of `manifest` with 200, or 503 while there is none (a service that cannot be asked); a 200 answer of `/embedding`
  * carries the header `X-Embedding-Space` with `stamp` when there is one, and its vectors have `dimensions` components.
  * Without any of it the stub is the endpoint of a declared identity of three dimensions, as before. `embeddingRequests`
  * keeps the bodies of the `/embedding` calls; `beforeManifest` runs before a `/manifest` call is answered. */
final class ProviderStub(val base: String) {
  val chatCalls = new AtomicInteger(0)
  val embeddingCalls = new AtomicInteger(0)
  val manifestCalls = new AtomicInteger(0)
  @volatile var manifest: Option[String] = None
  @volatile var stamp: Option[String] = None
  @volatile var dimensions: Int = 3
  /** What a 200 answer of `/chat` and of `/embedding` reports as its `usage`, when there is one. */
  @volatile var usage: Option[Json] = None
  /** The body of a 200 answer of `/chat` to the request body it is given, where a case gives one (the reply of an MCP
    * test's model); none, as for every request while no case sets it: the annotation of the request's fragments. */
  @volatile var chatReply: String => Option[String] = _ => None
  @volatile var beforeManifest: Int => Unit = _ => ()
  val embeddingRequests = new java.util.concurrent.ConcurrentLinkedQueue[String]()
  /** Runs before an `/embedding` call is answered, after its stamp was taken. */
  @volatile var beforeEmbedding: Int => Unit = _ => ()
  /** Publishes `served` and stamps the embedding answers with its id, as a service that serves it does. */
  def serve(served: ponygirls.retrieval.EmbeddingManifest): Unit = { manifest=Some(served.json.noSpaces); stamp=Some(served.id); dimensions=served.space.dimensions }
  def manifestUrl: String = s"$base/manifest"
  @volatile var chat: Int => Int = _ => 200
  @volatile var embedding: Int => Int = _ => 200
  @volatile var partial: Int => Boolean = _ => false
  @volatile var stall: (String,Int) => Boolean = (_,_) => false
  @volatile var beforeChat: Int => Unit = _ => ()
  /** That 200 answer of `/chat` is a streamed body of `oversizedBytes`, far above any response bound (the client reads
    * maxBytes + 1 of it and stops, before its end). */
  @volatile var oversized: Int => Boolean = _ => false
  val oversizedBytes: Int = 4*1024*1024
  val stallFor: scala.concurrent.duration.FiniteDuration = scala.concurrent.duration.DurationInt(2).seconds
  def configure(config: Config): Config =
    config.copy(annotation=config.annotation.copy(endpoint=s"$base/chat"),embedding=config.embedding.copy(endpoint=s"$base/embedding"))
}
object ProviderStub {
  private def chatAnswer(body: String,partial: Boolean): String = {
    val messages=Wire.parse(body).hcursor.get[List[Json]]("messages").toOption.get
    val source=Wire.parse(messages(1).hcursor.get[String]("content").toOption.get)
    val all=source.hcursor.get[List[Json]]("fragments").toOption.get.size
    val fragments=if(partial) (all/2).max(1) else all
    val previous=source.hcursor.downField("previous").focus.exists(!_.isNull)
    val parts=Json.obj("parts"->Json.arr(Json.obj("kind"->Json.fromString("Problem"),
      "start"->Json.obj("fragmentIndex"->Json.fromInt(0),"scalarOffset"->Json.fromInt(0)),
      "end"->Json.obj("fragmentIndex"->Json.fromInt(fragments),"scalarOffset"->Json.fromInt(0)),
      "continuePrevious"->Json.fromBoolean(previous),"summary"->Json.fromString("synthetic goal"),"tags"->Json.arr(Json.fromString("synthetic")))))
    Json.obj("choices"->Json.arr(Json.obj("finish_reason"->Json.fromString("stop"),"message"->Json.obj("content"->Json.fromString(parts.noSpaces))))).noSpaces
  }
  private def embeddingAnswer(body: String,dimensions: Int): String = {
    val inputs=Wire.parse(body).hcursor.get[List[Json]]("input").toOption.get.size
    Json.obj("data"->Json.arr((0 until inputs).map(i => Json.obj("index"->Json.fromInt(i),"embedding"->Json.arr((Json.fromInt(1)::List.fill(dimensions-1)(Json.fromInt(0)))*)))*)).noSpaces
  }
  def resource: Resource[IO,ProviderStub] = Resource.suspend(IO {
    val holder=new java.util.concurrent.atomic.AtomicReference[ProviderStub]()
    // A hook may block (a case holds a call until its server has done something): the handler is blocking work, so
    // that it holds no thread of the runtime, on which the server under test runs its timers and its sockets.
    val app: HttpApp[IO]=cats.data.Kleisli { request => request.as[String].flatMap { body => IO.blocking {
      val stub=holder.get
      val path=request.uri.path.renderString
      val (call,status,answer)=path match {
        case "/chat" => val n=stub.chatCalls.incrementAndGet(); stub.beforeChat(n); (n,stub.chat(n),() => stub.chatReply(body).getOrElse(chatAnswer(body,stub.partial(n))))
        case "/embedding" => val n=stub.embeddingCalls.incrementAndGet(); stub.embeddingRequests.add(body); val dimensions=stub.dimensions; (n,stub.embedding(n),() => embeddingAnswer(body,dimensions))
        case "/manifest" => val n=stub.manifestCalls.incrementAndGet(); val served=stub.manifest; stub.beforeManifest(n); (n,served.fold(503)(_ => 200),() => served.get)
        case other => (0,404,() => "{}")
      }
      // The stamp of an embedding answer is the one the service has when the request arrives.
      val stamped=if(path=="/embedding") stub.stamp else None
      if(path=="/embedding") stub.beforeEmbedding(call)
      (path,call,status,answer,stamped)
    } }.flatMap { (path,call,status,answer,stamped) =>
      val stub=holder.get
      val chunk=fs2.Chunk.array(("{\"choices\":[" + " "*8180).getBytes(java.nio.charset.StandardCharsets.UTF_8).take(8192))
      val response=
        if(status==200 && path=="/chat" && stub.oversized(call)) Response[IO](Status.Ok).withBodyStream(fs2.Stream.chunk(chunk).repeatN((stub.oversizedBytes/8192).toLong))
        else if(status==200) stamped.foldLeft(Response[IO](Status.Ok).withEntity(stub.usage.filter(_ => path=="/chat" || path=="/embedding").fold(answer())(reported => Wire.parse(answer()).mapObject(_.add("usage",reported)).noSpaces)))((response,id) => response.putHeaders(org.http4s.Header.Raw(org.typelevel.ci.CIString("X-Embedding-Space"),id)))
        else Response[IO](Status.fromInt(status).toOption.get).withEntity("{}")
      if(holder.get.stall(path,call)) IO.sleep(holder.get.stallFor).as(response) else IO.pure(response)
    }}
    // The shutdown bound: a case's client is released before the stub, and an answer that the client abandoned (the
    // oversized one, cut off at the response bound) would otherwise hold the release for the server's default 30 s.
    EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).withShutdownTimeout(scala.concurrent.duration.DurationInt(1).second).build.map { server =>
      val stub=new ProviderStub(s"http://127.0.0.1:${server.address.getPort}"); holder.set(stub); stub
    }
  })
}
/** A job as the provider back-off cases read it from its store (ContractStore.job). `leaseSeconds`: what is left of its
  * lease or hold, its `until` less the store's clock (read after the job), in seconds. */
final case class JobRow(state: String,attempts: Int,error: Option[String],stage: Option[String],leaseSeconds: Option[Double],transientFailures: Int)
/** One case of the provider back-off contracts: an empty store of the case's leg under the case's configuration, whose
  * model endpoints are the loopback stub's, a model client for the stub, and the worker's lines. A case reads a job as the
  * store keeps it and moves the store's time (ContractStore.job, now, advance); it works on the store's archive unless it
  * gives a worker another one. */
final case class ProviderCase[+S <: ContractStore](store: S,stub: ProviderStub,client: org.http4s.client.Client[IO]) {
  val log=new WorkerLog
  def config: Config = store.config
  def archive: SessionArchive = store.archive
  def worker(archive: SessionArchive=archive,config: Config=config): Worker = ProviderBackoffFixtures.worker(archive,config,client,log.logger)
  def claim(w: Worker,config: Config=config): Boolean = ProviderBackoffFixtures.once(w,config)
  def row(id: UUID): JobRow = {
    val job=store.job(id); val now=store.now
    JobRow(job.state.toString,job.attempts,job.error,job.stage.map(_.toString),job.until.map(end => java.time.Duration.between(now,end).toNanos/1e9),job.consecutive)
  }
  /** The window reservations of the job's annotation ledger. */
  def ledger(id: UUID): Int = store.evidence(id).reservations
  /** The end of the job's hold has come: store time moves on by the whole delay of the job's count of consecutive
    * failures (which moves every lease and hold of the store). Nothing moves for a job that is not held. */
  def due(id: UUID): Unit = { val job=store.job(id); if(job.state==chronicle.api.JobState.Queued && job.until.nonEmpty) store.advance(Jobs.transientBackoff.delay(job.consecutive)) }
  /** The owner's claimable job, claimed through the archive's port with the lease of a worker's claim. */
  def claimed(owner: String): Claim = archive.claim(archive.knownProfiles,ClaimScope.Owner(owner),ProviderBackoffFixtures.leaseSeconds).get
  /** The owner's job after `attempts` charged failures, each a claim ended by `fail`: Queued, without a hold. */
  def charge(owner: String,attempts: Int): Unit = (1 to attempts).foreach(_ => archive.fail(claimed(owner),"model-timeout",IndexingStage.Annotation))
  /** The owner's job after `count` transient storage failures in a row, each a claim ended by `holdTransient` and its
    * hold's end passed: Queued and claimable, its attempts refunded, its count of consecutive failures at `count`. */
  def failTransiently(owner: String,count: Int): Unit = (1 to count).foreach { n =>
    archive.holdTransient(claimed(owner),None,scala.concurrent.duration.Deadline.now+scala.concurrent.duration.DurationInt(30).seconds) match {
      case TransientOutcome.Held(consecutive,_) if consecutive==n => store.advance(Jobs.transientBackoff.delay(n))
      case other => throw new IllegalStateException(s"transient failure $n of the job of $owner was not held as the count's next: $other")
    }
  }
  def lines(prefix: String): List[String] = log.lines.filter(_.startsWith(prefix))
  def ingest(owner: String,request: chronicle.api.IngestRequest=Fixtures.snapshot()): UUID = archive.ingest(owner,request).jobId
}
object ProviderBackoffFixtures {
  /** The claim orders (`indexing.claimOrder`): every store claims in both (JobClaims). A contract runs its cases of an order
    * once per order, on each of its legs. */
  val orders: List[ClaimOrderSetting] = List(ClaimOrderSetting.SourceId,ClaimOrderSetting.Waiting)
  /** The lease of a worker's claim, in seconds. */
  val leaseSeconds: Int = Worker.Leases.production.lease.toSeconds.toInt
  def configured(config: Config,order: ClaimOrderSetting,continuations: Boolean,backoff: Boolean): Config = {
    val capacity=order match {
      case ClaimOrderSetting.SourceId => config.indexing
      case ClaimOrderSetting.Waiting => config.indexing.copy(annotationSessions=3,claimOrder=ClaimOrderSetting.Waiting,bulkLanes=1)
    }
    config.copy(indexing=capacity.copy(annotationContinuations=continuations,providerBackoff=backoff))
  }
  /** The stub, a model client for it and a case's configuration: the fixture's under `order` and the two flags, its model
    * endpoints the stub's, then `adjust`ed. No store. */
  def provided(order: ClaimOrderSetting,continuations: Boolean,backoff: Boolean,adjust: Config => Config=identity)(f: (Config,ProviderStub,org.http4s.client.Client[IO]) => Unit): Unit =
    provider.use { (stub,client) => IO(f(adjust(stub.configure(configured(Fixtures.config(),order,continuations,backoff))),stub,client)) }.unsafeRunSync()
  /** A case on an empty store of `adapter`. */
  def scenario(adapter: StoreAdapter,order: ClaimOrderSetting,continuations: Boolean,backoff: Boolean,adjust: Config => Config=identity)(f: ProviderCase[ContractStore] => Unit): Unit =
    provided(order,continuations,backoff,adjust)((config,stub,client) => adapter.store(config)(store => f(ProviderCase(store,stub,client))))
  /** A case that only PostgreSQL has, on the emptied database: its store is PostgreSQL's, for what the case plants and
    * reads by SQL (`store.db`) and asks of the PostgreSQL archive alone (`store.postgres`). */
  def postgresOnly(order: ClaimOrderSetting,continuations: Boolean,backoff: Boolean,adjust: Config => Config=identity)(f: ProviderCase[PostgresStore] => Unit): Unit =
    provided(order,continuations,backoff,adjust)((config,stub,client) => PostgresAdapter.database(config)(store => f(ProviderCase(store,stub,client))))
  /** A worker of `config` over the stub through the production annotator, embedder and ModelHttp. */
  def worker(archive: SessionArchive,config: Config,client: org.http4s.client.Client[IO],logger: logstage.IzLogger): Worker = {
    val http=ProviderBackoffFixtures.http(client,config)
    WorkerFixture(archive,new OpenAIProblemPassageAnnotator(http,config),ModelFixtures.embedder(http,config),config,IndexProfileCatalog.current(config),
      ModelAdmission.make(config.indexing).unsafeRunSync(),logger,ModelFixtures.failureBackoff,ModelFixtures.snapshots)
  }
  /** As `worker`, with its model admission and its lanes' cool-down given. */
  def workerWith(archive: SessionArchive,config: Config,client: org.http4s.client.Client[IO],logger: logstage.IzLogger,admission: ModelAdmission,coolDown: Worker.CoolDown): Worker = {
    val http=ProviderBackoffFixtures.http(client,config)
    WorkerFixture(archive,new OpenAIProblemPassageAnnotator(http,config),ModelFixtures.embedder(http,config),config,IndexProfileCatalog.current(config),
      admission,logger,ModelFixtures.failureBackoff,ModelFixtures.snapshots,Worker.Leases.production,coolDown)
  }
  /** The production ModelHttp of `config` (its statuses typed when `indexing.providerBackoff` is on) over `client`. */
  def http(client: org.http4s.client.Client[IO],config: Config): ModelHttp = {
    val clock=new JavaModelTelemetryClock(java.time.Clock.systemUTC(),cats.effect.Clock[IO])
    (for { telemetry <- ModelTelemetry.make(clock); admission <- ModelAdmission.make(config.indexing) } yield new ModelHttp(client,telemetry,admission,ModelHttp.Statuses.of(config),ModelFixtures.marks)).unsafeRunSync()
  }
  /** One claim of `worker` in the configured order: today's iteration, or the first fresh lane of the waiting order. */
  def once(worker: Worker,config: Config): Boolean = ClaimOrderMode.of(config) match {
    case ClaimOrderMode.SourceId => worker.once.unsafeRunSync()
    case ClaimOrderMode.Waiting(largeLanes,bulkLanes) => worker.onceInLane(ClaimLane.of(largeLanes+bulkLanes,largeLanes,bulkLanes)).unsafeRunSync()
  }
  /** The stub and a model client for it; the client's transport deadline is above every case's call deadline, which
    * JsonHttp applies per call from the configuration. */
  def provider: Resource[IO,(ProviderStub,org.http4s.client.Client[IO])] =
    for { stub <- ProviderStub.resource; client <- ponygirls.retrieval.JsonHttp.client(scala.concurrent.duration.DurationInt(5).seconds) } yield (stub,client)
}
object ProviderSources {
  /** A source of `count` user messages (64 fragments make a window). */
  def source(count: Int,label: String="synthetic message"): chronicle.api.IngestRequest = {
    val messages=(0 until count).map(i => chronicle.api.Message(s"m$i",None,"user",s"$label $i",None,i)).toList
    val raw=messages.map(m => Json.obj("id"->Json.fromString(m.id),"text"->Json.fromString(m.text)).noSpaces+"\n").mkString
    Fixtures.snapshot().copy(messages=messages,files=List(chronicle.api.RawFile("source.jsonl",Wire.hash(raw),raw)),digest=Wire.hash(raw))
  }
  /** The next revision of `first`'s source, with `count` messages. */
  def append(first: chronicle.api.IngestRequest,count: Int,revision: Int): chronicle.api.IngestRequest =
    source(count).copy(requestId=UUID.randomUUID(),source=first.source,expectedRevision=revision)
}
