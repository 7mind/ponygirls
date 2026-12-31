package blabber

import blabber.IndexStartContract.Staged
import blabber.application.{ManualTime, PostLimiter}
import blabber.auth.{AccountLayer, PublishedAuth, Standing}
import blabber.domain.{Caller, FaultCode}
import blabber.http.{Accounts, Connections, Http, LiveHub, LiveTiming, Reply, Routes, Session, TestClock, WebRoot}
import blabber.retrieval.SearchIndex
import blabber.storage.{ModelMeasurements, PostgresBlabberStorage}
import blabber.support.*
import blabber.support.Fixtures.{Alice, Bob, Projection, limits}
import blabber.support.ManifestServer.NativeDimensions
import cats.effect.{IO, Ref, Resource}
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.Path
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.concurrent.atomic.{AtomicInteger, AtomicReference}
import org.http4s.{Header, Method, Request, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{ImperativeRuntime, IndexingChoice, IndexingPolicy, IndexingPreferenceSql, IndexingService, PasswordHasher, UnitsOpen}
import ponygirls.retrieval.*
import ponygirls.retrieval.postgres.PostgresManifestLedger
import ponygirls.runtime.{JdbcDatabase, JdbcPoolSizing, RuntimeFailure, UebaHttp}
import ponygirls.wire.Ueba
import scala.concurrent.duration.*
import scala.util.Using

/** The Models view of a server from its embedding clients to its answers, on PostgreSQL, the store that keeps the
  * models' readings: the start of the index by the code `Main` starts with ([[IndexStart]], as `IndexStartContract`
  * composes it) against a controlled embedding service ([[ManifestServer]]), the recorder the start gave its two
  * clients, [[ServingModels]] over the storage's measurements, the chat and search services with the library's worker,
  * and the production routes with the real account layer and the plane (as `blabber.http.Routes` composes them).
  *
  * The loop is `ServingModels`' own, under a wall clock and a sleep that a case moves ([[ManualTime]]): no case waits
  * for a minute, and a case that needs a written minute moves the clock to the boundary and reads the answer until
  * the minute is in it. `ModelReadingsWriterTest` (`shared/model-http`) holds the loop's production values; a
  * server's clock and sleep are `Main`'s, which `PostgresMainSuite` and the integration driver run. */
final class PostgresModelsMountSuite extends ChatSuite {
  private val temp = new TempPaths
  override def afterEach(context: AfterEach): Unit = try temp.release() finally super.afterEach(context)
  /** An empty credential file: the controlled service asks for no authentication. */
  private def credential(): Path = temp.file("blabber-embedding-credential", "")

  private val First = ManifestServer.manifest("checkpoint-1", NativeDimensions)
  private val Second = ManifestServer.manifest("checkpoint-2", NativeDimensions)
  /** A person may opt out (the shared policy's members): one case turns an account's indexing off. */
  private val Policy = IndexingPolicy(defaultEnabled = true, allowOptIn = true, allowOptOut = true)
  private val ledger = new PostgresManifestLedger(PostgresManifestLedger.AdapterTable, SearchIndex.Namespace)
  private val Unwatched = ManifestTiming(1.hour, 5.seconds)
  private val Summary = ModelsPlane.Root
  private val Hour = ModelsPlane.Root + "/history/1h"
  private val MinutesTable = "pony_retrieval_model_minutes"
  /** The place of a minute among the sixty points of the hour's history when the answer's time is the boundary after it. */
  private val LastWritten = 58
  private val AMinute = 1.minute
  private val SessionOfAlice = "pi:a1"
  private val SessionOfBob = "pi:b1"
  private val Kestrel = "harbour kestrel"
  private val Osprey = "harbour osprey"
  private val Plover = "harbour plover"

  /** What a case has: a controlled embedding service, the lane's database, migrated and empty, as the case reads it
    * beside its servers, and the clock of its servers' Models view, which stands twenty seconds into a minute of
    * the day of the run when the case begins (a message's retention is judged by the real clock) and moves only when
    * the case moves it. `minute` is the minute the clock began in, `boundary` and `next` the two boundaries after it. */
  private final class Case(val service: ManifestServer, val database: JdbcDatabase, val time: ManualTime, val minute: Instant) {
    val began: Instant = minute.plusSeconds(20)
    val boundary: Instant = minute.plusSeconds(60)
    val next: Instant = minute.plusSeconds(120)
    def minutes: IO[Long] = database.transaction { c =>
      Using.resource(c.createStatement())(statement => Using.resource(statement.executeQuery(s"SELECT count(*) FROM $MinutesTable")) { rows => rows.next(); rows.getLong(1) })
    }
    def adoptions: IO[List[AdoptedManifest]] = database.transaction(c => ledger.on(c).history(ManifestLedger.MaxHistory))
    /** The account's own choice of whether its messages are indexed, as its account plane sets it. */
    def choose(account: String, choice: IndexingChoice): IO[Unit] =
      database.transaction(c => IndexingPreferenceSql.store(c, IndexingService.Blabber, Policy).setChoice(account, choice)).void
  }
  private def check(name: String)(body: Case => IO[Unit])(implicit location: munit.Location): Unit = test(name)(run((for {
    service <- ManifestServer.resource
    database <- PostgresAdapter.database(PostgresAdapter.config)
    minute <- Resource.eval(IO.realTimeInstant.map(_.truncatedTo(ChronoUnit.MINUTES)))
    time <- Resource.eval(ManualTime.create(minute.plusSeconds(20)))
  } yield new Case(service, database, time, minute)).use(body)))

  private def retrieval(embedding: Option[EmbeddingConfig]): RetrievalConfig =
    RetrievalConfig(Projection, embedding, maxConcurrent = 2, maxQueued = 8, batchSize = 4, leaseSeconds = 120, pollInterval = 500.millis)
  private def reported(world: Case): Option[EmbeddingConfig] = Some(EmbeddingConfig.Reported(world.service.transport(credential()), world.service.manifestUrl))

  /** The storage's measurements with what a case puts around the reads of the view: `reads` counts each read of the
    * readings and of the record of manifests, and `before` runs before each read of the readings. */
  private final class Observed(inner: ModelMeasurements, reads: AtomicInteger, before: IO[Unit]) extends ModelMeasurements {
    val readings: ModelReadingsStore = new ModelReadingsStore {
      def unit[A](work: ModelReadings => A): IO[A] = inner.readings.unit(work)
      def read[A](deadline: FiniteDuration)(work: ModelHistory => A): IO[A] = IO(reads.incrementAndGet()) *> before *> inner.readings.read(deadline)(work)
      def failureCode(error: Throwable): Option[String] = inner.readings.failureCode(error)
    }
    def recording: ModelReadingsStore = inner.recording
    val adoptions: AdoptionHistory = new AdoptionHistory {
      def last(limit: Int): IO[List[AdoptedManifest]] = IO(reads.incrementAndGet()) *> inner.adoptions.last(limit)
    }
    def probe(clock: IO[Instant]): IndexProbe = inner.probe(clock)
  }

  /** A serving process over the case's database: the index its start opened, its services, the composition of its
    * Models view, its routes, what its log was told (the start's lines, the loop's and the routes'), and how often
    * its view read the readings or the record of manifests. */
  private final class Server(val index: Indexed, val world: World, val models: ServingModels, val routes: Routes, val reads: AtomicInteger) {
    def measured: Option[MeasuredEmbedding] = index.embedding.flatMap(_.measured)
    def binding: BoundEmbedding = index.embedding.getOrElse(fail("the start bound no embedding service")).binding
    /** One poll of the library's worker as the start makes it. */
    def once: IO[Boolean] = index.worker(world.time.now).getOrElse(fail("the start made no worker")).once
    /** The worker until no job is due: how many jobs it had. */
    def drained: IO[Int] = once.flatMap(worked => if (worked) drained.map(_ + 1) else IO.pure(0))
    def said: IO[Vector[String]] = routes.lines.get
    /** The dashboard's request of the view: a `GET` with the session's cookie and `Accept`, and nothing else (no actor,
      * no origin, no version); `headers` are what a case adds or sends in the cookie's place. */
    def asked(method: Method, target: String, headers: (String, String)*): IO[Reply] =
      routes.send(((("Host" -> Accounts.Host) +: ("Accept" -> Ueba.MediaType) +: headers)).foldLeft(Request[IO](method, Uri.unsafeFromString(target)))((request, header) =>
        request.putHeaders(Header.Raw(CIString(header._1), header._2))))
    def signedIn(session: Session, target: String): IO[Reply] = asked(Method.GET, target, "Cookie" -> session.cookie)
    def token(secret: String, target: String): IO[Reply] = asked(Method.GET, target, "Authorization" -> ("Bearer " + secret))
    def signedOut(target: String): IO[Reply] = asked(Method.GET, target)
    /** An answer of the view to Alice's browser session. */
    def answer(target: String): IO[Json] = routes.session("alice").flatMap(signedIn(_, target)).map { reply =>
      assertEquals(reply.status, 200, s"$target: ${reply.code}")
      reply.json
    }
  }
  /** A start of a server under `embedding` over the case's database, in the order of `Main`: the layout and the open
    * index on a pool of the process's own, the account layer on the storage's accounts, the services, the projection
    * at start, the Models view over the storage's measurements, the routes; then the server until the resource ends,
    * its loop beside it where it has one. The start's clock, the services' clock and the clock of the Models view
    * stand where the case's clock stands; the case moves the last. `before` runs before each read of the readings
    * that the view makes. */
  private def serving(world: Case, embedding: Option[EmbeddingConfig], timing: ManifestTiming, before: IO[Unit]): Resource[IO, Server] = for {
    pool <- JdbcDatabase.resource(PostgresAdapter.config, JdbcPoolSizing.compatible(PostgresAdapter.config.limits))
    at <- Resource.eval(world.time.now)
    lines <- Resource.eval(Ref.of[IO, Vector[String]](Vector.empty))
    log = (line: String) => lines.update(_ :+ line)
    published = new PublishedAuth(Accounts.auth)
    opening = PostgresBlabberStorage.opening(pool, Projection, Policy, new Standing(() => published.current))
    laid <- Resource.eval(new IndexStart(opening, retrieval(embedding), timing, IO.pure(at), log, Staged.named).layout)
    index <- laid.opened
    clock = new TestClock(at)
    accounts <- ImperativeRuntime.resource(clock, PasswordHasher.Pbkdf2).evalMap { runtime =>
      AccountLayer.create(UnitsOpen.counted(index.storage.accounts), index.storage.declared, published, runtime, Policy, UebaHttp.projected,
        Http.labelled, Http.BodyReadTimeout, log)
    }
    _ <- Resource.eval(accounts.install(Accounts.auth))
    services <- Resource.eval(World.create(index.storage.chat, index.storage.background, limits, PostLimiter.Capacity, othersDirectAllowed = true,
      SearchSetup(index.queries, CandidatePolicy.candidatesPerLeg, Projection), at))
    _ <- Resource.eval(index.project(services.reproject))
    reads = new AtomicInteger
    kept = index.storage.models.getOrElse(fail("the PostgreSQL storage keeps the models' readings"))
    models = new ServingModels(new Observed(kept, reads, before), index.embedding.flatMap(_.measured), world.time.now, world.time.sleep, log)
    hub <- LiveHub.resource(services.chat, services.chat, services.commits, Fixtures.live, LiveTiming(Routes.Heartbeat), services.time, log)
    connections <- Resource.eval(Connections.create)
    readsFail <- Resource.eval(Ref.of[IO, Boolean](false))
    sessions <- Resource.eval(Ref.of[IO, Map[String, Session]](Map.empty))
    ws <- Resource.eval(WebSocketBuilder2[IO])
    http = new Http(accounts.callers, accounts.origins, accounts.accounts, services.chat, services.search, hub, connections, new WebRoot(None, accounts.origins),
      Some(models), Http.maxRequestBytes(limits), log)
    registry <- Routes.providers
    routes = new Routes(services, http, hub, accounts, clock, lines, connections, readsFail, sessions, ws, index.storage, registry)
    // As `Main` runs it beside its other loops: started once the server is composed, cancelled before its pool closes.
    _ <- Resource.make(models.loop.getOrElse(IO.never).start)(_.cancel)
  } yield new Server(index, services, models, routes, reads)
  private def serving(world: Case, embedding: Option[EmbeddingConfig]): Resource[IO, Server] = serving(world, embedding, Unwatched, IO.unit)

  private def member(json: Json, path: String*): Json = path.foldLeft(json)((at, name) => at.hcursor.downField(name).focus.getOrElse(fail(s"the answer has no ${path.mkString(".")}: ${json.noSpaces}")))
  private def number(json: Json, path: String*): Long = member(json, path*).as[Long].fold(throw _, identity)
  /** How many minutes of each of the sixty points of the hour a process recorded. */
  private def covered(history: Json): List[Int] = member(history, "covered").as[List[Int]].fold(throw _, identity)
  /** The entry of the embedding role's `purpose` in a history; none when the range has no reading of it. */
  private def entry(history: Json, purpose: String): Option[Json] =
    member(history, "calls").asArray.getOrElse(fail("calls is no array")).find(entry => member(entry, "role") == Json.fromString("embedding") && member(entry, "purpose") == Json.fromString(purpose))
  /** The index as a summary gives it: the minute of the reading, the messages the index is to hold, those embedded,
    * waiting and returned by a failed attempt; none while no reading is stored. */
  private def indexOf(summary: Json): Option[(String, Long, Long, Long, Long)] = Option.unless(member(summary, "index").isNull)(
    (member(summary, "index", "minute").asString.getOrElse(fail("the index has no minute")), number(summary, "index", "sources"), number(summary, "index", "embedded"), number(summary, "index", "pending"), number(summary, "index", "failed")))
  /** The loop has done what it does at its start, or after a pass, and sleeps until `boundary`. */
  private def waiting(world: Case, boundary: Instant): IO[Unit] = world.time.sleeping(_ == boundary)
  /** The clock passes `boundary` while the loop waits for it, and the loop's write of the minute before it is in the
    * hour's history: the answer. */
  private def written(world: Case, server: Server, boundary: Instant): IO[Json] = for {
    _ <- waiting(world, boundary)
    now <- world.time.now
    _ <- world.time.advance(java.time.Duration.between(now, boundary).toNanos.nanos)
    _ <- eventually("the minute before " + boundary)(server.answer(Hour).map(covered(_)(LastWritten) == 1))
    history <- server.answer(Hour)
  } yield history
  /** A refusal as Blabber answers one: its status, its code and message, and its `Cache-Control` headers. */
  private def refusal(reply: Reply): (Int, String, String, List[String]) = {
    if (reply.status == 200) fail("expected a refusal, answered 200")
    val failure = reply.failure
    (reply.status, failure.code, failure.message, reply.all("Cache-Control"))
  }
  private val NoStore = List("no-store")
  private val Unauthorized = (401, "unauthorized", "invalid credentials", NoStore)
  private val Unknown = (404, "not-found", "unknown operation", NoStore)
  private val Unavailable = (503, "unavailable", "service unavailable", NoStore)
  /** A refusal that does not renew the session: a refusal is no answer of the view. */
  private def unrenewed(reply: Reply): (Int, String, String, List[String]) = {
    assertEquals(reply.all("Set-Cookie").size, 0, "a refusal sets no cookie")
    refusal(reply)
  }
  private def attached(server: Server, caller: Caller, session: String, nick: String): IO[Unit] = server.world.attach(caller, session, nick).void

  check("an embedding call of the documents' client and one of the queries' client are counted by the one recorder the start gave both, the loop writes them as the minute that ended when the clock passes its boundary, and the routes answer them to a signed-in person: one completed call of each purpose with its text, in that minute and in no other; the summary names the bound manifest, verified, its adoption as the record holds it, and one message embedded of one") { world =>
    world.service.serve(First) *> serving(world, reported(world)).use { server => for {
      adopted <- world.adoptions.map(_.headOption)
      _ = assertEquals((adopted.map(_.manifest), server.measured.map(_.adoption)), (Some(First), adopted.map(AdoptionKey.of)), "the key the loop writes under is the record's adoption")
      _ = assertEquals(server.models.loop.nonEmpty, true)
      _ <- attached(server, Alice, SessionOfAlice, "api") *> server.world.post(Alice, SessionOfAlice, Kestrel)
      worked <- server.once
      _ = assertEquals(worked, true)
      page <- server.world.find(Alice, "harbour", RetrievalMode.Semantic)
      _ = assertEquals((page.hits.map(_.message.body), page.pending), (Vector(Kestrel), 0L))
      before <- server.answer(Hour)
      _ = assertEquals((covered(before).sum, member(before, "calls")), (0, Json.arr()), "nothing is written before the boundary")
      history <- written(world, server, world.boundary)
      _ = assertEquals(covered(history), List.fill(LastWritten)(0) ++ List(1, 0))
      _ = assertEquals((member(history, "from"), member(history, "until"), member(history, "stepSeconds")),
        (Json.fromString(world.next.minus(1, ChronoUnit.HOURS).toString), Json.fromString(world.next.toString), Json.fromInt(60)))
      documents = entry(history, "documents").getOrElse(fail("no entry of the documents: " + history.noSpaces))
      queries = entry(history, "queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
      // The message's body is one chunk, sent in one request; a query is one text.
      _ = assertEquals((number(documents, "range", "completed"), number(documents, "range", "texts"), number(documents, "range", "cancelled"), member(documents, "range", "failed")), (1L, 1L, 0L, Json.obj()))
      _ = assertEquals((number(queries, "range", "completed"), number(queries, "range", "texts"), number(queries, "range", "cancelled"), member(queries, "range", "failed")), (1L, 1L, 0L, Json.obj()))
      _ = assertEquals(member(documents, "completed").as[List[Option[Long]]].fold(throw _, identity), List.fill(LastWritten)(None) ++ List(Some(1L), None))
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding", "manifest", "id"), member(summary, "embedding", "source"), member(summary, "embedding", "identity", "state"), member(summary, "embedding", "adopted", "id")),
        (Json.fromString(First.id), Json.fromString("reported"), Json.fromString("verified"), Json.fromString(First.id)))
      _ = assertEquals(member(summary, "embedding").hcursor.keys.map(_.toSet), Some(Set("manifest", "source", "identity", "adopted", "earlier")), "Blabber never says that it is rebuilding")
      _ = assertEquals(summary.hcursor.keys.map(_.toSet), Some(Set("version", "at", "embedding", "index")), "Blabber has no annotation model")
      // The loop asked the index at the boundary: the one message, embedded, read in the minute that ended.
      _ = assertEquals(indexOf(summary), Some((world.minute.toString, 1L, 1L, 0L, 0L)))
      _ = assertEquals(member(history, "index", "embedded").as[List[Option[Long]]].fold(throw _, identity), List.fill(LastWritten)(None) ++ List(Some(1L), None))
    } yield () }
  }

  check("the index as the view counts it: the messages it is to hold are those whose sender's account has its messages indexed, and embedded are those the worker published; after a restart under another manifest the summary names the earlier one with what the index held under it and the minute of that reading, and has no index of its own until the restarted server's loop has written its first minute; then the index is that server's reading, in which every such message waits under the new manifest") { world =>
    for {
      _ <- world.service.serve(First)
      _ <- serving(world, reported(world)).use { server => for {
        _ <- attached(server, Alice, SessionOfAlice, "api") *> attached(server, Bob, SessionOfBob, "worker")
        _ <- server.world.post(Alice, SessionOfAlice, Kestrel) *> server.world.post(Bob, SessionOfBob, Osprey) *> server.world.post(Alice, SessionOfAlice, Plover)
        _ <- world.choose("bob", IndexingChoice.Disable)
        // The message of the account that refuses is never claimed: the worker has the two others.
        jobs <- server.drained
        _ = assertEquals(jobs, 2)
        _ <- written(world, server, world.boundary)
        summary <- server.answer(Summary)
        _ = assertEquals(indexOf(summary), Some((world.minute.toString, 2L, 2L, 0L, 0L)), "the third message is in none of the four numbers")
        _ = assertEquals(member(summary, "embedding", "earlier"), Json.arr())
      } yield () }
      left <- world.minutes
      _ <- world.service.serve(Second)
      _ <- serving(world, reported(world)).use { server => for {
        _ <- IO(assertEquals(server.index.embedding.map(_.adoption), Some(Adoption.Adopted(Second, Some(First)))))
        // The loop has done what it does at its start and waits for its first boundary: it has written no minute.
        _ <- waiting(world, world.next)
        rows <- world.minutes
        _ = assertEquals(rows, left, "the restarted server has written nothing yet")
        summary <- server.answer(Summary)
        // The earlier server's reading is within the hour, and it is of the earlier adoption: it is no index of this server.
        _ = assertEquals(indexOf(summary), None, "no reading of the index under the adoption this server is bound under")
        earlier = member(summary, "embedding", "earlier").asArray.getOrElse(fail("earlier is no array"))
        _ = assertEquals(earlier.map(entry => (member(entry, "manifest", "id"), member(entry, "from"), member(entry, "until"), entry.hcursor.downField("embedded").focus, entry.hcursor.downField("at").focus)),
          Vector((Json.fromString(First.id), Json.fromString(world.began.toString), Json.fromString(world.boundary.toString), Some(Json.fromInt(2)), Some(Json.fromString(world.minute.toString)))))
        _ = assertEquals((member(summary, "embedding", "manifest", "id"), member(summary, "embedding", "adopted", "id")), (Json.fromString(Second.id), Json.fromString(Second.id)))
        // The first server's stop wrote its part of the minute too: the index of that minute is this server's reading,
        // written by its loop under the key the plane was given.
        _ <- world.time.advance(AMinute)
        _ <- eventually("the index read under the new manifest")(server.answer(Summary).map(indexOf(_).nonEmpty))
        again <- server.answer(Summary)
        _ = assertEquals(indexOf(again), Some((world.boundary.toString, 2L, 0L, 2L, 0L)), "what is embedded again after a change of manifest is seen in the counts")
        _ = assertEquals(member(again, "embedding", "earlier").asArray.map(_.map(entry => (member(entry, "manifest", "id"), entry.hcursor.downField("embedded").focus))),
          Some(Vector((Json.fromString(First.id), Some(Json.fromInt(2))))), "the earlier model keeps what the index held under it")
      } yield () }
    } yield ()
  }

  check("who reads the view: a request without a credential is refused unauthorized; of every kind of credential that is no live browser session, a bearer token that authenticates (a person's, an administrator's and a service account's configured one, an issued one without a cookie) is forbidden in the words of every route that serves a browser session, and an unknown, a disabled account's and a revoked token, a session cookie with a forged value, the cookie of a session that was signed out and a token beside the session's cookie are unauthorized; a session that names another version, another host or another origin is refused as on every route; the view's reads not made for any of them; a browser session is answered without X-Account-Actor, and the same with the actor of another account, its cookie renewed and its account in the request log under the route models; an administrator's session is answered the same") { world =>
    world.service.serve(First) *> serving(world, reported(world)).use { server => for {
      // The loop has done what it does at its start: nothing of the server moves.
      _ <- waiting(world, world.boundary)
      alice <- server.routes.session("alice")
      bob <- server.routes.session("bob")
      root <- server.routes.session("root")
      acting = (path: String, body: Json) => server.routes.account(Method.POST, path, Some(alice.cookie), Some(body), Routes.ActorHeader -> alice.actor).map { reply =>
        assertEquals(reply.status, 200, path)
        reply.json.hcursor
      }
      laptop = Json.obj("name" -> Json.fromString("laptop"), "scopes" -> Json.arr(Json.fromString("api")))
      // Two tokens issued in the dashboard to alice's account, the second revoked; and a second session of hers, signed
      // out (the fixture then forgets it: `alice` is her first session, which lives).
      issued <- acting("/tokens", laptop).map(_.get[String]("secret").fold(_ => fail("an issued token without a secret"), identity))
      revoked <- acting("/tokens", laptop).map(reply => (reply.downField("token").get[String]("id").fold(_ => fail("an issued token without an id"), identity),
        reply.get[String]("secret").fold(_ => fail("an issued token without a secret"), identity)))
      _ <- acting(s"/tokens/${revoked._1}/revoke", Json.obj())
      ended <- server.routes.forget("alice") *> server.routes.session("alice")
      _ <- server.routes.signOut(ended).map(reply => assertEquals(reply.status, 200, "the sign-out of the second session"))
      _ <- server.routes.forget("alice")
      // A cookie of the session's name whose value no sign-in gave: alice's own, its last character another.
      forged = alice.cookie.init + (if (alice.cookie.last == 'A') 'B' else 'A')
      old <- server.asked(Method.GET, Summary, "Cookie" -> alice.cookie, "Accept" -> "application/json")
      _ = assertEquals((old.status, old.bytes.length, old.all("Set-Cookie"), old.all("Cache-Control")), (406, 0, Nil, NoStore))
      nobody <- List(Summary, Hour, ModelsPlane.Root + "/history/7d", "/api/models/other").traverse(server.signedOut(_).map(refusal))
      _ = assertEquals(nobody.distinct, List(Unauthorized))
      // Every kind of credential Blabber knows that is no live browser session, at the summary and at a history: what
      // each is answered. A bearer token that authenticates is told that the route serves a browser session; one that
      // does not, and a cookie that names no live session, are nobody.
      needsSession = (403, "forbidden", "this operation needs a browser session", NoStore)
      bearer = (secret: String) => "Authorization" -> ("Bearer " + secret)
      kinds = List[(String, List[(String, String)], (Int, String, String, List[String]))](
        ("an unknown token", List(bearer(Accounts.Unknown)), Unauthorized),
        ("a person's configured token", List(bearer(Accounts.Alice)), needsSession),
        ("an administrator's configured token", List(bearer(Accounts.Root)), needsSession),
        ("a service account's configured token", List(bearer(Accounts.Ci)), needsSession),
        ("a disabled account's configured token", List(bearer(Accounts.Mallory)), Unauthorized),
        ("an issued token, without a cookie", List(bearer(issued)), needsSession),
        ("an issued token that was revoked", List(bearer(revoked._2)), Unauthorized),
        ("a session cookie with a forged value", List("Cookie" -> forged), Unauthorized),
        ("the cookie of a session that was signed out", List("Cookie" -> ended.cookie), Unauthorized),
        ("a token beside the session's cookie", List("Cookie" -> alice.cookie, bearer(Accounts.Alice)), Unauthorized))
      answered <- kinds.flatTraverse { case (kind, headers, _) => List(Summary, Hour).traverse(target =>
        server.asked(Method.GET, target, headers*).map(reply => (kind, if (reply.status == 200) (200, "answered", target, Nil) else unrenewed(reply)))) }
      _ = assertEquals(answered, kinds.flatMap { case (kind, _, expected) => List.fill(2)((kind, expected)) })
      // The route's admission is every route's: the version, then the transport, before the credential. Each of the
      // three is looked at, so that one that is answered is named beside the others.
      elsewhere <- List(Http.VersionHeader -> "9.9.9", "Host" -> "other.test", "Origin" -> "http://evil.test").traverse(header =>
        server.asked(Method.GET, Summary, "Cookie" -> alice.cookie, header).map(reply => if (reply.status == 200) (200, "answered", header._1, Nil) else unrenewed(reply)))
      _ = assertEquals(elsewhere, List((400, "version-mismatch", "unsupported API version", NoStore), (403, "forbidden", "disallowed host", NoStore),
        (403, "forbidden", "disallowed origin", NoStore)))
      _ = assertEquals(server.reads.get, 0, "none of them read anything of the readings or of the record of manifests")
      before <- server.said.map(_.size)
      plain <- server.signedIn(alice, Summary)
      _ = assertEquals((plain.status, plain.all("Cache-Control"), plain.all("Set-Cookie").exists(_.startsWith(alice.cookie + ";")), server.reads.get > 0), (200, NoStore, true, true),
        "the signed-in person is answered, and the session's cookie is renewed as on every route")
      other <- server.asked(Method.GET, Summary, "Cookie" -> alice.cookie, Routes.ActorHeader -> bob.actor)
      _ = assertEquals((other.status, other.all("Set-Cookie").exists(_.startsWith(alice.cookie + ";")), member(other.json, "embedding", "manifest", "id")), (200, true, Json.fromString(First.id)),
        "the route does not read the actor")
      // An administrator's session is a browser session as any other: the same answer.
      administrator <- server.signedIn(root, Summary)
      _ = assertEquals((administrator.status, member(administrator.json, "embedding", "manifest", "id")), (200, Json.fromString(First.id)), "an administrator's session")
      rows <- server.said.map(_.drop(before).flatMap(line => io.circe.parser.parse(line).toOption).map(row => (member(row, "route"), member(row, "status"), row.hcursor.downField("userId").focus, row.hcursor.downField("tokenId").focus)))
      _ = assertEquals(rows, Vector.fill(2)((Json.fromString("models"), Json.fromInt(200), Some(Json.fromString("alice")), Some(Json.fromString(alice.credentialId)))) :+
        (Json.fromString("models"), Json.fromInt(200), Some(Json.fromString("root")), Some(Json.fromString(root.credentialId))))
    } yield () }
  }

  check("under /api/models/ a signed-in person is told Blabber's own refusals: another path and another method are an unknown operation, a query string is invalid in the words of every route, a store that fails and an answer that fails otherwise are unavailable with Retry-After, the second with one fixed line in the log; each with the one no-store, none renews the session, and none names the account in the request log") { world =>
    val failing = new AtomicReference(Option.empty[Throwable])
    world.service.serve(First) *> serving(world, reported(world), Unwatched, IO.defer(failing.get.fold(IO.unit)(IO.raiseError))).use { server => for {
      alice <- server.routes.session("alice")
      before <- server.said.map(_.size)
      unknown <- List(server.signedIn(alice, "/api/models/v2"), server.signedIn(alice, ModelsPlane.Root + "/history/2h"), server.signedIn(alice, ModelsPlane.Root + "/"),
        server.asked(Method.POST, Summary, "Cookie" -> alice.cookie)).traverse(_.map(unrenewed))
      _ = assertEquals(unknown.distinct, List(Unknown))
      query <- server.signedIn(alice, Summary + "?range=1h").map(unrenewed)
      _ = assertEquals(query, (400, "invalid", "query parameters are not supported", NoStore))
      _ = failing.set(Some(RuntimeFailure("admission-timeout")))
      store <- List(Summary, Hour).traverse(server.signedIn(alice, _))
      _ = assertEquals(store.map(reply => (unrenewed(reply), reply.all("Retry-After"))).distinct, List((Unavailable, List(Http.UnavailableRetryAfterSeconds.toString))))
      quiet <- server.said.map(_.drop(before).filterNot(_.startsWith("{")))
      _ = assertEquals(quiet, Vector.empty, "a store that failed is no line of the plane")
      _ = failing.set(Some(new IllegalStateException("retrieval invariant: a row of the case")))
      other <- List(Summary, Hour).traverse(server.signedIn(alice, _))
      _ = assertEquals(other.map(reply => (unrenewed(reply), reply.all("Retry-After"))).distinct, List((Unavailable, List(Http.UnavailableRetryAfterSeconds.toString))))
      said <- server.said.map(_.drop(before))
      _ = assertEquals(said.filterNot(_.startsWith("{")), Vector.fill(2)("blabber: models plane: a stored row failed its read"))
      rows = said.flatMap(line => io.circe.parser.parse(line).toOption).map(row => (member(row, "route"), row.hcursor.downField("userId").focus))
      _ = assertEquals(rows.distinct, Vector((Json.fromString("models"), None)))
    } yield () }
  }

  check("a caller whose session has ended when the readings have been read is refused unauthorized, whatever was read; and one whose session has ended when a read of the readings has failed is refused unauthorized too, and is not told that the store was away") { world =>
    val ending = new AtomicReference(IO.unit)
    world.service.serve(First) *> serving(world, reported(world), Unwatched, IO.defer(ending.get)).use { server => for {
      alice <- server.routes.session("alice")
      _ = ending.set(server.routes.signOut(alice).void)
      ended <- server.signedIn(alice, Hour)
      _ = assertEquals((unrenewed(ended), server.reads.get > 0), (Unauthorized, true))
      bob <- server.routes.session("bob")
      read = server.reads.get
      _ = ending.set(server.routes.signOut(bob) *> IO.raiseError(RuntimeFailure("admission-timeout")))
      failed <- server.signedIn(bob, Summary)
      _ = assertEquals((unrenewed(failed), server.reads.get > read), (Unauthorized, true))
    } yield () }
  }

  check("while the embedding service reports another manifest the summary says that the binding holds, with the reported manifest beside the bound one, and a search by meaning refused by the hold is a failed call of the queries under model-identity in the minute's history") { world =>
    world.service.serve(First) *> serving(world, reported(world), IndexStartContract.Timing, IO.unit).use { server => for {
      _ <- attached(server, Alice, SessionOfAlice, "api")
      _ <- world.service.serve(Second)
      _ <- eventually("the binding holds")(server.binding.state.map { case IdentityState.Changed(_, _) => true; case _ => false })
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding", "identity", "state"), member(summary, "embedding", "identity", "reported", "id"), member(summary, "embedding", "manifest", "id")),
        (Json.fromString("changed"), Json.fromString(Second.id), Json.fromString(First.id)))
      _ <- expectFault(server.world.find(Alice, "harbour", RetrievalMode.Semantic), FaultCode.Unavailable)
      history <- written(world, server, world.boundary)
      queries = entry(history, "queries").getOrElse(fail("no entry of the queries: " + history.noSpaces))
      _ = assertEquals((number(queries, "range", "completed"), member(queries, "range", "failed")), (0L, Json.obj("model-identity" -> Json.fromInt(1))))
    } yield () }
  }

  check("a server without an embedding endpoint has no loop and writes no reading; its routes answer a signed-in person that no embedding is configured, with no index and an hour in which nothing was recorded") { world =>
    serving(world, None).use { server => for {
      _ <- IO(assertEquals((server.index.embedding.isEmpty, server.models.loop.isEmpty), (true, true)))
      _ <- attached(server, Alice, SessionOfAlice, "api") *> server.world.post(Alice, SessionOfAlice, Kestrel)
      _ <- world.time.advance(AMinute) *> world.time.advance(AMinute)
      summary <- server.answer(Summary)
      _ = assertEquals((member(summary, "embedding"), member(summary, "index")), (Json.Null, Json.Null))
      history <- server.answer(Hour)
      _ = assertEquals((covered(history).sum, member(history, "calls")), (0, Json.arr()))
      rows <- world.minutes
      _ = assertEquals(rows, 0L)
    } yield () }
  }

  check("a server without an embedding endpoint reads nothing of what a server with one wrote before it: the minute stays in the store, and neither its history of the hour and of the day that hold that minute nor its summary answer anything of it or read the store") { world =>
    for {
      _ <- world.service.serve(First)
      _ <- serving(world, reported(world)).use { server => for {
        _ <- attached(server, Alice, SessionOfAlice, "api") *> server.world.post(Alice, SessionOfAlice, Kestrel)
        worked <- server.once
        _ = assertEquals(worked, true)
        _ <- server.world.find(Alice, "harbour", RetrievalMode.Semantic)
        history <- written(world, server, world.boundary)
        _ = assertEquals((covered(history), entry(history, "documents").nonEmpty, entry(history, "queries").nonEmpty), (List.fill(LastWritten)(0) ++ List(1, 0), true, true))
      } yield () }
      rows <- world.minutes
      _ = assert(rows > 0L, "the earlier server's minute is in the store")
      _ <- serving(world, None).use { server => for {
        _ <- IO(assertEquals((server.index.embedding.isEmpty, server.models.loop.isEmpty), (true, true)))
        // The clock stands where the earlier server left it: the minute it wrote is in the hour and in the day asked for.
        summary <- server.answer(Summary)
        _ = assertEquals((member(summary, "at"), member(summary, "embedding"), member(summary, "index")), (Json.fromString(world.boundary.toString), Json.Null, Json.Null))
        answers <- List(Hour, ModelsPlane.Root + "/history/24h").traverse(server.answer)
        _ = assertEquals(answers.map(history => (covered(history).sum, member(history, "calls"))), List((0, Json.arr()), (0, Json.arr())), "nothing of the earlier server's minute is answered")
        _ = assertEquals(server.reads.get, 0, "the readings and the record of manifests were not read")
      } yield () }
      kept <- world.minutes
      _ = assertEquals(kept, rows, "the rows stay as they are until a server with an endpoint expires them")
    } yield ()
  }
}
