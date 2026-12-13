package manure

import cats.effect.{Deferred,IO,Ref,Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.Files
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.{AtomicInteger,AtomicReference}
import manure.{api => wire}
import manure.plugins.RuntimeServices
import munit.FunSuite
import org.http4s.{Header,Method,Request,Response,Status,Uri}
import org.typelevel.ci.CIString
import ponygirls.auth.{AccountJson,CredentialGate,FastPasswordHasher}
import ponygirls.retrieval.*
import ponygirls.runtime.{JdbcDatabase,RuntimeFailure}
import scala.concurrent.duration.*

/** The Models view of a server from its embedding client to its answers, on PostgreSQL, the one store of Manure:
  * `Main.resourcesWatching`' start (the production graph, on an owned database, with the interval of the binding's
  * watch given by the case) against a controlled embedding service ([[ControlledEmbedding]]), and over the started
  * services the composition of the view ([[ServingModels]]) and the production routes with it.
  *
  * The loop is `ServingModels`' own, under a wall clock and a sleep that a case moves ([[Time]]): no case waits for a
  * minute, and a case that needs a written minute moves the clock to the boundary and reads the answer until the
  * minute is in it. `ModelReadingsWriterTest` (`shared/model-http`) holds the loop's production values; a server's
  * clock and sleep are the graph's, which the target suite runs (`manure/tests/test_target_models.py`,
  * `test_browser_models.py`). The time of an adoption is the start's own clock, the system's: no case reads it.
  */
final class ModelsMountPostgresSuite extends FunSuite:
  override val munitTimeout: Duration = 120.seconds
  private val keyword = "modelsneedle"
  private val Authority = "127.0.0.1:47329"
  private val Origin = "http://" + Authority
  private val First = manifest("revision-1")
  private val Revised = manifest("revision-2")
  /** Where a case's clock stands at its start, twenty seconds into a minute, and the boundaries after it. */
  private val Started = Instant.parse("2026-12-05T12:00:20Z")
  private val Minute = Instant.parse("2026-12-05T12:00:00Z")
  private val Boundary = Instant.parse("2026-12-05T12:01:00Z")
  private val NextBoundary = Instant.parse("2026-12-05T12:02:00Z")
  /** The place of a minute among the sixty points of the hour's history when the answer's time is the boundary after it. */
  private val LastWritten = 58
  /** A watch that does not ask by itself within a case, and one short enough for a case to wait for. */
  private val Unwatched = SearchEmbedding.Watch(1.hour,5.seconds)
  private val Watched = SearchEmbedding.Watch(25.millis,5.seconds)
  private val Summary = ModelsPlane.Root
  private val Hour = ModelsPlane.Root + "/history/1h"
  private val Day = ModelsPlane.Root + "/history/24h"
  private val MinutesTable = "pony_retrieval_model_minutes"
  private val NoStore = List("no-store")
  private val NilId = new java.util.UUID(0L,0L)

  private def manifest(revision: String): EmbeddingManifest =
    EmbeddingManifest(EmbeddingSpace("controlled-models",revision,3,false,"query:","doc:","cosine"),
      Some(ManifestDetails("Controlled models","0"*64,"fixture runtime","float32","mean",512,4,List(3,2))))

  /** A wall clock and a sleep that the case moves: a sleeper wakes when the clock has reached its time, and not
    * before; one that is cancelled is no sleeper any more. */
  private final class Time(state: Ref[IO,(Instant,List[(Instant,Deferred[IO,Unit])])]):
    val clock: IO[Instant] = state.get.map(_._1)
    def sleep(duration: FiniteDuration): IO[Unit] = Deferred[IO,Unit].flatMap { woken =>
      state.modify { (now,waiting) =>
        val at = now.plusNanos(duration.toNanos)
        if at.isAfter(now) then ((now,(at,woken) :: waiting),woken.get.onCancel(state.update((now,waiting) => (now,waiting.filterNot(_._2 eq woken))))) else ((now,waiting),IO.unit)
      }.flatten
    }
    def advance(to: Instant): IO[Unit] = state.modify { (_,waiting) => val (due,later) = waiting.partition(!_._1.isAfter(to)); ((to,later),due.traverse_(_._2.complete(()))) }.flatten
    /** How many sleep: a server's loop is its one sleeper, while it waits for its minute boundary. */
    def sleepers: IO[Int] = state.get.map(_._2.size)

  /** What a case has: the configuration of a deployment on an empty owned database, the token of its first manager,
    * a controlled embedding service, the credential file of the block, and its time. */
  private final class World(val config: Config,val token: String,val service: ControlledEmbedding,credential: String,val time: Time):
    /** The configuration whose embedding service reports its identity. */
    val reported: Config = config.copy(embedding=Some(EmbeddingSettings(EmbeddingTransport(service.operationUrl,credential,5.seconds,4096,16,1024,4096),
      EmbeddingIdentity.Reported(service.manifestUrl),1,0,16,30,1.second)))
  private def world(body: World => IO[Unit]): Unit = BackendFixture.configuration.flatMap { (config,token,_) => for
    service <- ControlledEmbedding.unreachable
    credential <- Resource.eval(IO.blocking(Files.writeString(config.dataDir.getParent.resolve("embedding-credential"),"")))
    time <- Resource.eval(Ref.of[IO,(Instant,List[(Instant,Deferred[IO,Unit])])]((Started,Nil)).map(new Time(_)))
  yield new World(config,token,service,credential.toString,time) }.use(body).unsafeRunSync()

  /** The store's measurements with what a case puts around the reads of the view: `reads` counts each read of the
    * readings and of the ledger, and `before` runs before each read of the readings. */
  private final class Observed(inner: ModelMeasurements,reads: AtomicInteger,before: IO[Unit]) extends ModelMeasurements:
    val readings: ModelReadingsStore = new ModelReadingsStore:
      def unit[A](work: ModelReadings => A): IO[A] = inner.readings.unit(work)
      def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO(reads.incrementAndGet()) *> before *> inner.readings.read(deadline)(work)
      def failureCode(error: Throwable): Option[String] = inner.readings.failureCode(error)
    def recording: ModelReadingsStore = inner.recording
    val adoptions: AdoptionHistory = new AdoptionHistory:
      def last(limit: Int): IO[List[AdoptedManifest]] = IO(reads.incrementAndGet()) *> inner.adoptions.last(limit)
    def probe(clock: IO[Instant]): IndexProbe = inner.probe(clock)

  /** A serving process over the case's store: its started services, the composition of its Models view, and its
    * routes as a signed-in user, a token and nobody ask them. `reads` counts the view's reads of the store, `lookups`
    * the units of work the routes' accounts ran. */
  private final class Server(val services: RuntimeServices,val models: ServingModels,http: Http,accounts: Accounts,auth: Auth,world: World,
    val session: String,val reads: AtomicInteger,val lookups: AtomicInteger):
    private val producer: Identity = auth.authenticate(world.token).get
    /** One poll of the production worker. */
    def once: IO[Boolean] = services.worker.once()
    /** The worker until no job is due: how many jobs it had. */
    def drained: IO[Int] = once.flatMap(worked => if worked then drained.map(_ + 1) else IO.pure(0))
    /** An upload begun and left unfinished. */
    def begun(suffix: String): IO[Artifact] =
      services.artifacts.init(producer,InitUpload(s"$keyword $suffix",ArtifactKind.Directory,Visibility.Internal,Vector.empty,None,Vector.empty,None,None)).map(_.artifact)
    /** An artifact made ready: the name is its one chunk. */
    def upload(suffix: String): IO[Artifact] = begun(suffix).flatMap(draft => services.artifacts.finish(producer,draft.id))
    def search: IO[wire.SearchPage] =
      services.search.query(producer,wire.SearchQuery(keyword,wire.SearchMode.Semantic,wire.SearchFilter(None,None,None,Nil,None,None),20,None),world.config.apiOrigin)
    private def asked(method: Method,target: String,headers: Header.Raw*): IO[Response[IO]] =
      http.app.run((List(Header.Raw(CIString("Host"),Authority),Header.Raw(CIString("Accept"),"application/json")) ++ headers)
        .foldLeft(Request[IO](method,Uri.unsafeFromString(target)))((request,header) => request.putHeaders(header)))
    private val cookie = Header.Raw(CIString("Cookie"),session)
    private val bearer = Header.Raw(CIString("Authorization"),"Bearer " + world.token)
    /** The dashboard's request: a `GET` with the session's cookie and `Accept`, and nothing else. */
    def signedIn(target: String): IO[Response[IO]] = asked(Method.GET,target,cookie)
    def posted(target: String): IO[Response[IO]] = asked(Method.POST,target,cookie,Header.Raw(CIString("Origin"),Origin))
    def token(target: String): IO[Response[IO]] = asked(Method.GET,target,bearer)
    def both(target: String): IO[Response[IO]] = asked(Method.GET,target,cookie,bearer)
    def signedOut(target: String): IO[Response[IO]] = asked(Method.GET,target)
    /** The session's own request as a page of another origin would send it. */
    def from(origin: String,target: String): IO[Response[IO]] = asked(Method.GET,target,cookie,Header.Raw(CIString("Origin"),origin))
    private val (sessionName,secret) = { val parts = session.split("=",2); (parts(0),parts(1)) }
    /** Ends the session, as its user's sign-out does. */
    def signOut: IO[Unit] = accounts.logout(secret)
    /** A request with a token the signed-in user issued for themselves, as the account page issues one, and no cookie. */
    def issued(target: String): IO[Response[IO]] = for
      user <- accounts.browser(secret).map(_.getOrElse(fail("the session is not the user's")).userId)
      token <- accounts.issue(secret,"terminal",Vector(AccountJson.actor(user)))
      response <- asked(Method.GET,target,Header.Raw(CIString("Authorization"),"Bearer " + token.secret))
    yield response
    /** A request with the grant cookie of a content host for an artifact of the user, as a redeemed handoff sets it
      * there, offered to the management host. */
    def granted(target: String): IO[Response[IO]] = for
      artifact <- upload("granted")
      handoff <- services.artifacts.createGrant(producer,artifact.id)
      (grant,_) <- services.artifacts.redeem(artifact.id,handoff)
      name = Cookies.grantName(sessionName == Cookies.sessionName(true,false),sessionName == Cookies.sessionName(false,true),artifact.id,world.config.contentMode == "path")
      response <- asked(Method.GET,target,Header.Raw(CIString("Cookie"),name + "=" + grant))
    yield response
    /** A request with the session's cookie under a value that no session has: the session's own with its halves exchanged. */
    def forged(target: String): IO[Response[IO]] =
      asked(Method.GET,target,Header.Raw(CIString("Cookie"),sessionName + "=" + secret.drop(secret.length/2) + secret.take(secret.length/2)))
    /** An answer of the view to the signed-in user. */
    def answer(target: String): IO[Json] = signedIn(target).flatMap(response => response.as[String].map { text =>
      assertEquals(response.status.code,200,text)
      CurrentWire.parse(text)
    })
    /** The view's own answer, without the routes' admission: what the plane reads of the store and answers. A
      * request's admission reads its account, and that is a unit of work under the payload root's lease. */
    def view(target: String): IO[Json] = unadmitted.routes(Request[IO](Method.GET,Uri.unsafeFromString(target))).flatMap(response => response.as[String].map { text =>
      assertEquals(response.status.code,200,text)
      CurrentWire.parse(text)
    })
    private lazy val unadmitted = models.plane(ModelsPlaneSettings(_ => IO.unit,(status,body) => Response[IO](status).withEntity(body.noSpaces),
      code => Response[IO](Status.InternalServerError).withEntity(code),_ => IO.unit))
    /** The rows of the minutes' table. */
    def minutes: IO[Long] = services.postgresDiagnostics.get.database.transaction(c => Jdbc.rows(c,s"SELECT count(*) FROM $MinutesTable")(_.getLong(1)).head)

  /** `metadata` with every unit of work it runs counted. */
  private def counted(metadata: Metadata,units: AtomicInteger): Metadata = new Metadata:
    def transaction[A](body: MetadataTxn => A): IO[A] = IO(units.incrementAndGet()) *> metadata.transaction(body)
    override def read[A](body: MetadataReads => A): IO[A] = IO(units.incrementAndGet()) *> metadata.read(body)
  /** A start of a server with `config` over the case's store, and the server until the resource ends: the routes
    * over the started services as `HttpContract` builds its adapter, with the view composed under the case's time,
    * and the view's loop beside it where it has one, as `serve` runs it beside its other loops. `before` runs before
    * each read of the readings that the view makes. */
  private def serving(world: World,config: Config,watch: SearchEmbedding.Watch,before: IO[Unit]): Resource[IO,Server] = for
    services <- Main.resourcesWatching(config,watch,_ => IO.unit)
    reads = new AtomicInteger
    lookups = new AtomicInteger
    models = new ServingModels(new Observed(services.measurements.get,reads,before),services.embedding,world.time.clock,world.time.sleep,_ => IO.unit)
    served = config.copy(apiOrigin=ApiOrigin.parse(Origin),port=47329)
    auth = new Auth(served.users,served.accounts)
    metadata = counted(services.metadata,lookups)
    accounts = new Accounts(metadata,auth)
    gate <- CredentialGate.resource
    http = new Http(served,services.artifacts,new Catalogue(services.artifacts,served.limits,SystemDomainClock),auth,SystemDomainClock,services.search,accounts,
      new AccountPlane(metadata,auth,accounts,gate,FastPasswordHasher,SystemDomainClock,served.loginRatePerMinutePerIp),models)
    signedIn <- Resource.eval(http.app.run(Request[IO](Method.POST,Uri.unsafeFromString("/api/account/v1/login")).withEntity("""{"login":"owner","password":"fixture-password"}""")
      .putHeaders(Header.Raw(CIString("Host"),Authority),Header.Raw(CIString("Origin"),Origin),Header.Raw(CIString("Content-Type"),"application/json"))))
    session = signedIn.headers.headers.find(_.name == CIString("Set-Cookie")).map(_.value.takeWhile(_ != ';')).getOrElse(fail("the sign-in set no cookie: " + signedIn.status))
    _ <- Resource.make(models.loop.getOrElse(IO.never).start)(_.cancel)
  yield new Server(services,models,http,accounts,auth,world,session,reads,lookups)
  private def serving(world: World,config: Config): Resource[IO,Server] = serving(world,config,Unwatched,IO.unit)

  private def eventually(what: String)(holds: IO[Boolean]): IO[Unit] =
    def poll: IO[Unit] = holds.flatMap(reached => if reached then IO.unit else IO.sleep(10.millis) *> poll)
    poll.timeoutTo(60.seconds,IO.raiseError(new AssertionError(s"not reached: $what")))
  /** `work`, begun and awaited as long as [[eventually]] waits. Work that waits where it cannot be cancelled (a unit
    * of the store behind a lock) is left at that bound and ends when what it waits for does: the case goes on to
    * release that, and fails. */
  private def reached[A](what: String)(work: IO[A]): IO[A] =
    work.start.flatMap(_.joinWithNever.timeoutTo(60.seconds,IO.raiseError(new AssertionError(s"not reached: $what"))))
  /** `body` with a latch that `held` is given held until `body` has ended, whatever its outcome: then the holder
    * is let go and has ended before the outcome is the case's. */
  private def holding(held: CountDownLatch => IO[Unit])(body: IO[Unit]): IO[Unit] = for
    release <- IO(new CountDownLatch(1))
    holder <- held(release).start
    outcome <- body.attempt
    _ <- IO(release.countDown()) *> holder.join
    _ <- IO.fromEither(outcome)
  yield ()
  private def member(json: Json,path: String*): Json = path.foldLeft(json)((at,name) => at.hcursor.downField(name).focus.getOrElse(fail(s"the answer has no ${path.mkString(".")}: ${json.noSpaces}")))
  /** How many minutes of each of the sixty points of the hour a process recorded. */
  private def covered(history: Json): List[Int] = member(history,"covered").as[List[Int]].fold(throw _,identity)
  /** The loop has done what it does at its start, or after a pass, and waits for its next boundary. */
  private def waiting(time: Time): IO[Unit] = eventually("the loop waits for its boundary")(time.sleepers.map(_ == 1))
  /** The clock passes `boundary` while the loop waits for it, and the loop's write of the minute before it is in the
    * hour's history: the answer. */
  private def written(world: World,server: Server,boundary: Instant): IO[Json] =
    waiting(world.time) *> world.time.advance(boundary) *> eventually("the minute before " + boundary)(server.answer(Hour).map(covered(_)(LastWritten) == 1)) *> server.answer(Hour)
  /** The entry of the embedding role's `purpose` in a history; none when the range has no reading of it. */
  private def entry(history: Json,purpose: String): Option[Json] =
    member(history,"calls").asArray.getOrElse(fail("calls is no array")).find(entry => member(entry,"role") == Json.fromString("embedding") && member(entry,"purpose") == Json.fromString(purpose))
  private def number(json: Json,path: String*): Long = member(json,path*).as[Long].fold(throw _,identity)
  private def headers(response: Response[IO],name: String): List[String] = response.headers.headers.filter(_.name == CIString(name)).map(_.value)
  /** A refusal as Manure writes one: its status, its code in the envelope of the nil request id, its `Cache-Control`
    * headers, and whether it set a cookie. */
  private def refusal(response: Response[IO]): IO[(Int,wire.ErrorCode,List[String],Boolean)] = response.as[String].map { text =>
    if response.status.isSuccess then fail(s"expected a refusal, answered ${response.status.code}: ${text.take(200)}")
    val envelope = CurrentWire.decode(wire.ServerEnvelope.codecJson,CurrentWire.parse(text))
    assertEquals(envelope.requestId,NilId)
    (response.status.code,envelope.result.asInstanceOf[wire.Result.Error].failure.code,headers(response,"Cache-Control"),headers(response,"Set-Cookie").nonEmpty)
  }
  /** The index as a summary gives it: the minute of the reading, the artifacts the index is to hold, those embedded,
    * waiting and returned by a failed attempt; none while no reading is stored. */
  private def index(summary: Json): Option[(String,Long,Long,Long,Long)] = Option.unless(member(summary,"index").isNull)(
    (member(summary,"index","minute").asString.getOrElse(fail("the index has no minute")),number(summary,"index","sources"),number(summary,"index","embedded"),number(summary,"index","pending"),number(summary,"index","failed")))

  test("an embedding call of the worker and one of a query are counted by the recorder the client was given, the loop writes them as the minute that ended when the clock passes its boundary, and the routes answer them to the signed-in user: one completed call of each purpose with its text, in that minute and in no other; the summary names the bound manifest, verified, its adoption as the ledger holds it, and the one artifact embedded") { world { world =>
    world.service.serve(First) *> serving(world,world.reported).use { server => for
      adopted <- server.services.postgresDiagnostics.get.database.transaction(c => PostgresSearch.ledger.on(c).current)
      _ <- IO {
        assertEquals(server.services.embedding.measured.map(_.adoption),adopted.map(AdoptionKey.of),"the adoption the loop writes under is the ledger's")
        assertEquals(adopted.map(_.manifest.id),Some(First.id))
        assertEquals(server.models.loop.nonEmpty,true)
      }
      _ <- server.upload("harbour")
      worked <- server.once
      page <- server.search
      _ <- IO { assertEquals(worked,true); assertEquals(page.hits.size,1) }
      before <- server.answer(Hour)
      _ <- IO(assertEquals((covered(before).sum,member(before,"calls")),(0,Json.arr()),"nothing is written before the boundary"))
      history <- written(world,server,Boundary)
      summary <- server.answer(Summary)
      _ <- IO {
        assertEquals(covered(history),List.fill(LastWritten)(0) ++ List(1,0))
        assertEquals((member(history,"from"),member(history,"until"),member(history,"stepSeconds")),
          (Json.fromString("2026-12-05T11:02:00Z"),Json.fromString("2026-12-05T12:02:00Z"),Json.fromInt(60)))
        val documents = entry(history,"documents").getOrElse(fail("no entry of the documents: " + history.noSpaces))
        val queries = entry(history,"queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
        // The artifact's name is its one chunk; a query is one text.
        assertEquals((number(documents,"range","completed"),number(documents,"range","texts"),number(documents,"range","cancelled"),member(documents,"range","failed")),(1L,1L,0L,Json.obj()))
        assertEquals((number(queries,"range","completed"),number(queries,"range","texts"),number(queries,"range","cancelled"),member(queries,"range","failed")),(1L,1L,0L,Json.obj()))
        assertEquals(member(documents,"completed").as[List[Option[Long]]].fold(throw _,identity),List.fill(LastWritten)(None) ++ List(Some(1L),None))
        assertEquals((member(summary,"embedding","manifest","id"),member(summary,"embedding","source"),member(summary,"embedding","identity","state"),member(summary,"embedding","adopted","id")),
          (Json.fromString(First.id),Json.fromString("reported"),Json.fromString("verified"),Json.fromString(First.id)))
        assertEquals(member(summary,"embedding").hcursor.keys.map(_.toSet),Some(Set("manifest","source","identity","adopted","earlier")),"Manure never says that it is rebuilding")
        assertEquals(summary.hcursor.keys.map(_.toSet),Some(Set("version","at","embedding","index")),"Manure has no annotation model")
        // The loop asked the index at the boundary: the one artifact, embedded, read in the minute that ended.
        assertEquals(index(summary),Some((Minute.toString,1L,1L,0L,0L)))
        assertEquals(member(history,"index","embedded").as[List[Option[Long]]].fold(throw _,identity),List.fill(LastWritten)(None) ++ List(Some(1L),None))
      }
    yield () }
  }}

  test("the index as the view counts it: the artifacts it is to hold are the ready ones, an upload that is not finished is none of them, and embedded are those the worker published; after a restart under another manifest the summary names the earlier one with what the index held under it and the minute of that reading, and has no index of its own until the restarted server's loop has written its first minute; then the index is that server's reading, in which every artifact waits under the new manifest, which the index never held") { world { world =>
    for
      _ <- world.service.serve(First)
      left <- serving(world,world.reported).use { server => for
        _ <- server.upload("harbour") *> server.upload("meadow") *> server.begun("orchard")
        jobs <- server.drained
        _ <- written(world,server,Boundary)
        summary <- server.answer(Summary)
        _ <- IO {
          assertEquals(jobs,2)
          assertEquals(index(summary),Some((Minute.toString,2L,2L,0L,0L)),"the upload that is not finished is in none of the four numbers")
          assertEquals(member(summary,"embedding","earlier"),Json.arr())
        }
        // Read after the server's stop below would need a server: the rows are counted by the next one.
      yield () }
      _ <- world.service.serve(Revised)
      _ <- serving(world,world.reported).use { server => for
        // The loop has done what it does at its start and waits for its first boundary: it has written no minute.
        _ <- waiting(world.time)
        rows <- server.minutes
        summary <- server.answer(Summary)
        still <- server.minutes
        _ <- IO {
          assertEquals(server.services.embedding.measured.map(_.adoption.manifestId),Some(Revised.id))
          assertEquals(still,rows,"the restarted server has written nothing yet")
          // The earlier server's reading is within the hour, and it is of the earlier adoption: it is no index of this server.
          assertEquals(index(summary),None,"no reading of the index under the adoption this server is bound under")
          val earlier = member(summary,"embedding","earlier").asArray.getOrElse(fail("earlier is no array"))
          assertEquals(earlier.map(entry => (member(entry,"manifest","id"),entry.hcursor.downField("embedded").focus,entry.hcursor.downField("at").focus)),
            Vector((Json.fromString(First.id),Some(Json.fromInt(2)),Some(Json.fromString(Minute.toString)))))
          assertEquals((member(summary,"embedding","manifest","id"),member(summary,"embedding","adopted","id")),(Json.fromString(Revised.id),Json.fromString(Revised.id)))
        }
        // The first server's stop wrote its part of the minute too: the index of that minute is this server's reading,
        // written by its loop under the key the plane was given.
        _ <- world.time.advance(NextBoundary)
        _ <- eventually("the index read under the new manifest")(server.answer(Summary).map(index(_).nonEmpty))
        again <- server.answer(Summary)
        _ <- IO {
          assertEquals(index(again),Some((Boundary.toString,2L,0L,2L,0L)),"what is embedded again after a change of manifest is seen in the counts")
          assertEquals(member(again,"embedding","earlier").asArray.map(_.map(entry => (member(entry,"manifest","id"),entry.hcursor.downField("embedded").focus))),
            Some(Vector((Json.fromString(First.id),Some(Json.fromInt(2))))),"the earlier model keeps what the index held under it")
        }
      yield () }
    yield ()
  }}

  test("a request without a credential is refused unauthorized before anything is read: no unit of work of the accounts and none of the view's reads is made; a bearer token is refused unauthorized after its own lookup, a token beside the session as two credentials, and the session from a page of another origin as forbidden, the view's reads not made; a token the user issued, a content host's grant cookie and a session cookie of a forged value are refused unauthorized, nothing read; the session is answered with the one no-store and its cookie renewed") { world { world =>
    world.service.serve(First) *> serving(world,world.reported).use { server => for
      // The loop has done what it does at its start: nothing of the server moves.
      _ <- waiting(world.time)
      _ <- IO { server.lookups.set(0); server.reads.set(0) }
      nobody <- List(Summary,Hour,ModelsPlane.Root + "/history/7d","/api/models/other").traverse(server.signedOut(_).flatMap(refusal))
      _ <- IO {
        assertEquals(nobody.distinct,List((401,wire.ErrorCode.Unauthorized,NoStore,false)))
        assertEquals((server.lookups.get,server.reads.get),(0,0),"nothing reached the store")
      }
      agent <- List(Summary,Hour).traverse(server.token(_).flatMap(refusal))
      _ <- IO {
        assertEquals(agent.distinct,List((401,wire.ErrorCode.Unauthorized,NoStore,false)))
        assertEquals((server.lookups.get,server.reads.get),(2,0),"a token is looked up and reads nothing of the readings or the ledger")
      }
      two <- server.both(Summary).flatMap(refusal)
      foreign <- server.from("http://127.0.0.1:1",Summary).flatMap(refusal)
      // A content mount of the same host is no management path: the plane is not asked there.
      mounted <- server.signedIn("/view/" + "0"*32 + ModelsPlane.Root)
      _ <- IO {
        assertEquals(two,(400,wire.ErrorCode.AmbiguousCredentials,NoStore,false))
        assertEquals(foreign,(403,wire.ErrorCode.Forbidden,NoStore,false))
        assertEquals((mounted.status.isSuccess,server.reads.get),(false,0))
      }
      // Three more that are no signed-in user: a token the user issued, a content host's grant, a session's cookie
      // under a value that no session has.
      issued <- List(Summary,Hour).traverse(server.issued(_).flatMap(refusal))
      granted <- List(Summary,Hour).traverse(server.granted(_).flatMap(refusal))
      forged <- List(Summary,Hour).traverse(server.forged(_).flatMap(refusal))
      _ <- IO {
        assertEquals(issued.distinct,List((401,wire.ErrorCode.Unauthorized,NoStore,false)),"an issued token")
        assertEquals(granted.distinct,List((401,wire.ErrorCode.Unauthorized,NoStore,false)),"a content host's grant cookie")
        assertEquals(forged.distinct,List((401,wire.ErrorCode.Unauthorized,NoStore,false)),"a forged session cookie")
        assertEquals(server.reads.get,0,"none of them read the readings or the ledger")
      }
      allowed <- server.signedIn(Summary)
      same <- server.from(Origin,Summary)
      _ <- IO {
        assertEquals((allowed.status.code,headers(allowed,"Cache-Control"),headers(allowed,"Set-Cookie").map(_.takeWhile(_ != ';')),server.reads.get > 0),
          (200,NoStore,List(server.session),true),"the signed-in user is answered, and the session's cookie is renewed")
        assertEquals(same.status.code,200,"the management origin itself may be offered")
      }
    yield () }
  }}

  test("under /api/models/ the signed-in user is told Manure's own refusals: another path and another method are no operation, a query string is the envelope's fault, a store that fails and an answer that fails otherwise are unavailable with the time to ask again; each with the one no-store, and none renews the session") { world { world =>
    val failing = new AtomicReference(Option.empty[Throwable])
    world.service.serve(First) *> serving(world,world.reported,Unwatched,IO.defer(failing.get.fold(IO.unit)(IO.raiseError))).use { server => for
      unknown <- List(server.signedIn("/api/models/v2"),server.signedIn(ModelsPlane.Root + "/history/2h"),server.signedIn(ModelsPlane.Root + "/"),server.posted(Summary)).traverse(_.flatMap(refusal))
      query <- server.signedIn(Summary + "?range=1h").flatMap(refusal)
      _ <- IO(failing.set(Some(RuntimeFailure("admission-timeout"))))
      store <- List(Summary,Hour).traverse(server.signedIn)
      away <- store.traverse(refusal)
      _ <- IO(failing.set(Some(new IllegalStateException("retrieval invariant: a row of the case"))))
      other <- List(Summary,Hour).traverse(server.signedIn(_).flatMap(refusal))
      _ <- IO {
        assertEquals(unknown.distinct,List((404,wire.ErrorCode.NotFound,NoStore,false)))
        assertEquals(query,(400,wire.ErrorCode.BadEnvelope,NoStore,false))
        assertEquals(away.distinct,List((503,wire.ErrorCode.Unavailable,NoStore,false)))
        assertEquals(store.map(headers(_,"Retry-After")).distinct,List(List("5")))
        assertEquals(other.distinct,List((503,wire.ErrorCode.Unavailable,NoStore,false)))
      }
    yield () }
  }}

  test("a caller whose session ended while the readings were read is refused unauthorized, whatever was read, and also where the read failed: such a caller is not told that the store was away") { world { world =>
    val server = new AtomicReference(Option.empty[Server])
    val failing = new AtomicReference(false)
    val ended = IO.defer(server.get.getOrElse(fail("no server")).signOut) *> IO.defer(if failing.get then IO.raiseError(RuntimeFailure("admission-timeout")) else IO.unit)
    world.service.serve(First) *> serving(world,world.reported,Unwatched,ended).use { started => for
      _ <- IO(server.set(Some(started)))
      revoked <- started.signedIn(Hour).flatMap(refusal)
      _ <- IO(assertEquals((revoked,started.reads.get > 0),((401,wire.ErrorCode.Unauthorized,NoStore,false),true)))
    yield () } *> serving(world,world.reported,Unwatched,ended).use { started => for
      _ <- IO { server.set(Some(started)); failing.set(true) }
      unanswered <- started.signedIn(Summary).flatMap(refusal)
      _ <- IO(assertEquals((unanswered,started.reads.get > 0),((401,wire.ErrorCode.Unauthorized,NoStore,false),true)))
    yield () }
  }}

  test("while a unit of work of the process holds the payload root's lease, the view's reads of the readings and of the ledger are answered, and the loop's probe of the index and its write of the minute that ended are made: no unit of the view takes the lease") { world { world =>
    world.service.serve(First) *> serving(world,world.reported).use { server => for
      _ <- server.upload("harbour")
      worked <- server.once
      _ <- IO(assertEquals(worked,true))
      _ <- waiting(world.time)
      entered <- IO(new CountDownLatch(1))
      // A unit of work of the process, as a request or the worker runs one: its body is inside the lease until let go.
      _ <- holding(release => server.services.postgresDiagnostics.get.database.transaction { _ => entered.countDown(); release.await() }) { for
        _ <- reached("a body inside the root's lease")(IO.interruptible(entered.await()))
        before <- reached("the view's reads while the root's lease is held")((server.view(Summary),server.view(Hour)).tupled)
        _ <- IO(assertEquals((index(before._1),covered(before._2).sum),(None,0),"nothing is written before the boundary"))
        _ <- world.time.advance(Boundary)
        _ <- eventually("the loop's write of the minute that ended, while the root's lease is held")(server.view(Hour).map(covered(_)(LastWritten) == 1))
        summary <- server.view(Summary)
        // The index's reading is the probe's: the loop asked the index at the boundary, the lease held.
        _ <- IO(assertEquals(index(summary),Some((Minute.toString,1L,1L,0L,0L)),"the probe's reading, made while the root's lease is held"))
      yield () }
    yield () }
  }}

  test("while the loop's write of a minute waits for another transaction's lock on the minutes' table, a signed-in user's account read, a unit of work that takes the payload root's lease, is answered; the write is still waiting then, and is made once the lock is gone") { world { world =>
    world.service.serve(First) *> (serving(world,world.reported),JdbcDatabase.resource(world.config.database)).tupled.use { (server,beside) =>
      /** How many transactions wait for a lock on the minutes' table. */
      val waiters = beside.transaction(c => Jdbc.rows(c,s"SELECT count(*) FROM pg_locks l JOIN pg_class r ON r.oid=l.relation WHERE r.relname='$MinutesTable' AND NOT l.granted")(_.getLong(1)).head)
      for
        _ <- server.upload("harbour")
        worked <- server.once
        _ <- IO(assertEquals(worked,true))
        _ <- waiting(world.time)
        locked <- IO(new CountDownLatch(1))
        _ <- holding(release => beside.transaction { c => Jdbc.exec(c,s"LOCK TABLE $MinutesTable IN ACCESS EXCLUSIVE MODE"); locked.countDown(); release.await() }) { for
          _ <- reached("another transaction's lock on the minutes' table")(IO.interruptible(locked.await()))
          _ <- world.time.advance(Boundary)
          _ <- eventually("the loop's write waits for the lock")(waiters.map(_ == 1L))
          account <- reached("the account read while the loop's write waits")(server.signedIn("/api/account/v1"))
          still <- waiters
          _ <- IO {
            assertEquals(account.status.code,200)
            assertEquals(still,1L,"the loop's write is still waiting for the lock when the account read is answered")
          }
        yield () }
        _ <- eventually("the write of the minute that ended, once the lock is gone")(server.answer(Hour).map(covered(_)(LastWritten) == 1))
      yield ()
    }
  }}

  test("while the embedding service reports another manifest the summary says that the binding holds, with the reported manifest beside the bound one, and a query refused by the hold is a failed call under model-identity in the minute's history") { world { world =>
    world.service.serve(First) *> serving(world,world.reported,Watched,IO.unit).use { server => for
      _ <- world.service.serve(Revised)
      _ <- eventually("the binding holds")(server.services.embedding.binding.traverse(_.state).map(_.exists { case IdentityState.Changed(_,_) => true; case _ => false }))
      summary <- server.answer(Summary)
      held <- server.search.attempt
      history <- written(world,server,Boundary)
      _ <- IO {
        assertEquals((member(summary,"embedding","identity","state"),member(summary,"embedding","identity","reported","id"),member(summary,"embedding","manifest","id")),
          (Json.fromString("changed"),Json.fromString(Revised.id),Json.fromString(First.id)))
        assert(held.left.exists { case refused: DomainError => refused.code == "search-unavailable"; case _ => false },held.toString)
        val queries = entry(history,"queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
        assertEquals((number(queries,"range","completed"),member(queries,"range","failed")),(0L,Json.obj("model-identity" -> Json.fromInt(1))))
      }
    yield () }
  }}

  test("a lexical-only server has no loop and writes no reading; its routes answer the signed-in user that no embedding is configured, with no index and an hour in which nothing was recorded") { world { world =>
    serving(world,world.config).use { server => for
      _ <- server.upload("harbour")
      _ <- world.time.advance(Boundary) *> world.time.advance(NextBoundary)
      summary <- server.answer(Summary)
      history <- server.answer(Hour)
      rows <- server.minutes
      _ <- IO {
        assertEquals((server.services.embedding.measured.isEmpty,server.models.loop.isEmpty),(true,true))
        assertEquals((member(summary,"embedding"),member(summary,"index")),(Json.Null,Json.Null))
        assertEquals((covered(history).sum,member(history,"calls")),(0,Json.arr()))
        assertEquals(rows,0L)
      }
    yield () }
  }}

  test("a server without the embedding block reads nothing of what a server with the block wrote before it: the minute stays in the store, and neither its history of the hour and of the day that hold that minute nor its summary answer anything of it or read the store") { world { world =>
    for
      _ <- world.service.serve(First)
      _ <- serving(world,world.reported).use { server => for
        _ <- server.upload("harbour")
        worked <- server.once
        _ <- server.search
        history <- written(world,server,Boundary)
        _ <- IO(assertEquals((worked,covered(history),entry(history,"documents").nonEmpty,entry(history,"queries").nonEmpty),(true,List.fill(LastWritten)(0) ++ List(1,0),true,true)))
      yield () }
      _ <- serving(world,world.config).use { server => for
        rows <- server.minutes
        // The clock stands where the earlier server left it: the minute it wrote is in the hour and in the day asked for.
        summary <- server.answer(Summary)
        answers <- List(Hour,Day).traverse(server.answer)
        kept <- server.minutes
        _ <- IO {
          assert(rows > 0L,"the earlier server's minute is in the store")
          assertEquals((server.services.embedding.measured.isEmpty,server.models.loop.isEmpty),(true,true))
          assertEquals((member(summary,"at"),member(summary,"embedding"),member(summary,"index")),(Json.fromString(Boundary.toString),Json.Null,Json.Null))
          assertEquals(answers.map(history => (covered(history).sum,member(history,"calls"))),List((0,Json.arr()),(0,Json.arr())),"nothing of the earlier server's minute is answered")
          assertEquals(server.reads.get,0,"the readings and the ledger were not read")
          assertEquals(kept,rows,"the rows stay as they are until a server with the block expires them")
        }
      yield () }
    yield ()
  }}
