package haystack.http

import cats.effect.{IO, Ref}
import cats.syntax.all.*
import com.comcast.ip4s.{IpAddress, Port, SocketAddress}
import haystack.api
import haystack.application.TestItems
import haystack.auth.{AccountService, Auth, AuthFixtures, ImperativeRuntime}
import haystack.domain.QualifiedId
import haystack.storage.*
import io.circe.Json
import java.time.Clock
import org.http4s.{Header, Method, Request, Response, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.{IndexingPolicy, PasswordHasher}
import ponygirls.auth.http4s.AccountFrames
import ponygirls.wire.Ueba
import ponygirls.runtime.{JdbcFailure, RuntimeFailure}
import ponygirls.storage.{StorageFailure, StorageFailureClass}

/** What the routes, the item service behind them and the account service do when the store itself fails: stated once
  * through the production routes over a storage that fails where a case says ([[FailingStorage]]), and run on the
  * in-memory storage, on PostgreSQL and on ClickHouse. A failure is answered by its class alone: a unit beyond the
  * store's size bound (`unit-too-large`) as a request beyond a bound, `too-large`, which a client does not send
  * again; every other class, `unit-too-long` among them, and today's failures of the JDBC runtime, which carry none,
  * as `unavailable`: what PostgreSQL's own time bounds are answered as (`PostgresTimeBoundsHttpTest`). Each case fails
  * the same operation with all of them. */
abstract class StoreFailureHttpContract(adapter: StorageAdapter) extends ContractSuite {
  import AuthFixtures.*
  private val Host = "Host" -> "ts.test:8445"
  private val Origin = "Origin" -> Secure
  private val JsonBody = "Content-Type" -> "application/json"
  private val Bearer = "Authorization" -> ("Bearer " + AliceToken)
  /** The store's failures of today: the JDBC runtime's, which pass without a change on our side. */
  private val today: Vector[(String, Throwable)] = Vector(
    "a lost connection" -> JdbcFailure("database-unavailable", Some("08006")),
    "a full admission" -> RuntimeFailure("admission-timeout"))
  private val classified: Vector[(String, Throwable)] = StorageFailureClass.values.toVector.map(failureClass => failureClass.code -> StorageFailure(failureClass, None))
  private val unknown: Throwable = StorageFailure(StorageFailureClass.OutcomeUnknown, None)
  /** The local reverse proxy: a loopback peer that names its client as the right-most `X-Forwarded-For` element. */
  private val Proxied = Request.Connection(SocketAddress(IpAddress.fromString("127.0.0.1").get, Port.fromInt(8445).get),
    SocketAddress(IpAddress.fromString("127.0.0.1").get, Port.fromInt(50000).get), secure = false)

  private final class Served(val storage: FailingStorage, val store: StoreUnderTest, http: Http, ws: WebSocketBuilder2[IO], val notified: Ref[IO, Vector[(String, Long)]]) {
    def send(request: Request[IO]): IO[(Response[IO], String)] = http.routes(ws).orNotFound(request).flatMap { response =>
      val path = request.uri.path.renderString
      val value = if (path == "/mcp") response.as[String]
        else if (ApiClient.domain(path)) ApiClient.text(path, response)
        else AccountFrames.result(request, response).map(_.noSpaces)
      value.map(response -> _)
    }
    def send(method: Method, path: String, body: Option[String], headers: (String, String)*): IO[(Response[IO], String)] = {
      val plain = Request[IO](method, Uri.unsafeFromString(path))
      if (path.startsWith("/api/account/")) send(AccountFrames.request(method, path, body, headers*))
      else {
        val asked = if (ApiClient.domain(path)) ApiClient.request(plain, body.map(parsed)) else body.fold(plain)(plain.withEntity(_))
        send(headers.foldLeft(asked)((request, header) => request.putHeaders(Header.Raw(CIString(header._1), header._2))))
      }
    }
    def put(body: String): IO[(Response[IO], String)] = send(Method.POST, "/api/v1/put", Some(body), Host, Bearer)
    /** A sign-in of a client of its own, so that no case meets another one's sign-in window. */
    def signIn(client: String): IO[(Response[IO], String)] = send(AccountFrames.request(Method.POST, "/api/account/v1/login",
      Some(s"""{"login":"alice","password":"$AlicePassword"}"""), Host, Origin, "Content-Type" -> Ueba.MediaType,
      "X-Forwarded-For" -> s"203.0.113.250, $client").withAttribute(Request.Keys.ConnectionInfo, Proxied))
    def toldOf(key: String): IO[Vector[(String, Long)]] = notified.get.map(_.filter(_._1 == key))
  }
  private def check(name: String)(body: Served => IO[Unit]): Unit = test(name + " [" + adapter.label + "]") { directory { dir =>
    val auth = Auth.load(passwordConfig(dir))
    run(adapter.store.use { store => ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2).use { runtime => for {
      storage <- IO(new FailingStorage(store.open(ServerUnderTest.Policy, None, IndexingPolicy.defaults), new StoreFailures))
      _ <- storage.migrate(TestSupport.Activity)
      accounts = new AccountService(ponygirls.auth.UnitsOpen.counted(storage.accounts), () => auth, runtime, IndexingPolicy.defaults)
      _ <- accounts.install(auth)
      _ <- storage.initializeProjection
      hub <- LiveHub.create
      notified <- Ref.of[IO, Vector[(String, Long)]](Vector.empty)
      server = new ServerUnderTest(storage, accounts, hub, () => auth, None)
      http = server.routes(TestItems(storage.items, (key, revision) => notified.update(_ :+ (key -> revision)), IO.realTimeInstant), server.retrieval)
      ws <- WebSocketBuilder2[IO]
      _ <- body(new Served(storage, store, http, ws, notified))
    } yield () } })
  } }
  private def parsed(text: String): Json = io.circe.parser.parse(text).fold(throw _, identity)
  private def putBody(key: String, expected: Int, id: String): String =
    Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(TestSupport.doc("store failure")), expected, java.util.UUID.fromString(id))).noSpaces
  private def getBody(key: String): Option[String] = Some(Wire.encode(api.GetRequest.codecJson, api.GetRequest(key, None)).noSpaces)
  /** What a failed request of the item routes says: its status, the failure's code, message and revision, and `Retry-After`. */
  private def refusal(answer: (Response[IO], String)): (Int, (String, String, Option[Int]), Option[String]) = {
    val failure = Wire.decode(api.Failure.codecJson, parsed(answer._2))
    (answer._1.status.code, (failure.code, failure.message, failure.currentRevision), answer._1.headers.get(CIString("Retry-After")).map(_.head.value))
  }
  private val Unavailable = (503, ("unavailable", "unavailable", Option.empty[Int]), Option.empty[String])
  private val TooLarge = (413, ("too-large", "too large", Option.empty[Int]), Option.empty[String])
  /** A unit beyond the store's size bound: sent again as it is, it fails again. */
  private def beyondBounds(failure: Throwable): Boolean = StorageFailure.classOf(failure).contains(StorageFailureClass.UnitTooLarge)
  /** What the item routes answer to a failure of the store. */
  private def answer(failure: Throwable): (Int, (String, String, Option[Int]), Option[String]) = if (beyondBounds(failure)) TooLarge else Unavailable
  /** The revision and the replay flag of a write that was answered. */
  private def written(answer: (Response[IO], String)): (Int, Option[(Int, Boolean)]) =
    (answer._1.status.code, Option.when(answer._1.status.code == 200)(Wire.decode(api.PutResult.codecJson, parsed(answer._2))).map(result => result.revision -> result.replayed))

  check("a commit the store fails before it takes effect is answered by the failure's class, too-large for a unit beyond the store's size bound and unavailable for every other failure: nothing is written and nobody is told, and the same request sent again commits once") { s =>
    (today ++ classified).zipWithIndex.traverse_ { case ((label, failure), i) =>
      val key = s"p:refused$i"; val body = putBody(key, 0, TestSupport.requestId())
      for {
        before <- s.store.recordedWrites
        _ <- s.storage.failures.failNext(StorageOperation.ItemCommit, failure, FailurePoint.Refused)
        refused <- s.put(body)
        _ = assertEquals(refusal(refused), answer(failure), label)
        held <- s.storage.items.current(QualifiedId.decodeKey(key))
        after <- s.store.recordedWrites
        told <- s.toldOf(key)
        _ = assertEquals((held, after - before, told), (None, 0L, Vector.empty), label)
        again <- s.put(body)
        _ = assertEquals(written(again), (200, Some((1, false))), label)
        told <- s.toldOf(key)
        _ = assertEquals(told, Vector(key -> 1L), label)
      } yield ()
    }
  }

  check("a commit that took effect although the store then failed is answered as unavailable and tells nobody; the same request sent again is its recorded outcome, and a new request meets the revision it wrote") { s =>
    (today.take(1) :+ ("outcome-unknown" -> unknown)).zipWithIndex.traverse_ { case ((label, failure), i) =>
      val key = s"p:unknown$i"; val body = putBody(key, 0, TestSupport.requestId())
      for {
        before <- s.store.recordedWrites
        _ <- s.storage.failures.failNext(StorageOperation.ItemCommit, failure, FailurePoint.AfterCommit)
        failed <- s.put(body)
        _ = assertEquals(refusal(failed), Unavailable, label)
        held <- s.storage.items.current(QualifiedId.decodeKey(key))
        _ = assertEquals(held.map(_.revision), Some(1L), label)
        again <- s.put(body)
        _ = assertEquals(written(again), (200, Some((1, true))), label)
        // A retry under a new identity is another write: it is decided against the revision the first one left.
        other <- s.put(putBody(key, 0, TestSupport.requestId()))
        _ = assertEquals(refusal(other), (409, ("conflict", "conflict", Some(1)), None), label)
        after <- s.store.recordedWrites
        told <- s.toldOf(key)
        _ = assertEquals((after - before, told), (2L, Vector.empty), label)
      } yield ()
    }
  }

  check("the MCP put tool answers a failure of the store as a tool error, too-large for a unit beyond the store's size bound and unavailable for every other failure; the same call again commits, or is the recorded outcome of a commit that had taken effect") { s =>
    def call(key: String, id: String): IO[(Int, Json)] = s.send(Method.POST, "/mcp", Some(Json.obj("jsonrpc" -> Json.fromString("2.0"), "id" -> Json.fromInt(1),
      "method" -> Json.fromString("tools/call"), "params" -> Json.obj("name" -> Json.fromString("put"), "arguments" -> Json.obj("key" -> Json.fromString(key),
        "document_json" -> Json.fromString(TestSupport.doc("store failure")), "expected_revision" -> Json.fromInt(0), "request_id" -> Json.fromString(id)))).noSpaces),
      Host, JsonBody, Bearer, "Accept" -> "application/json, text/event-stream").map(answer => answer._1.status.code -> parsed(answer._2).hcursor.downField("result").focus.getOrElse(Json.Null))
    /** A tool's failure: the flag and its code and message. */
    def toolError(result: Json): (Option[Boolean], Option[String], Option[String]) = (result.hcursor.get[Boolean]("isError").toOption,
      result.hcursor.downField("structuredContent").get[String]("code").toOption, result.hcursor.downField("structuredContent").get[String]("message").toOption)
    def receipt(result: Json): (Option[Long], Option[Boolean]) =
      (result.hcursor.downField("structuredContent").get[Long]("revision").toOption, result.hcursor.downField("structuredContent").get[Boolean]("replayed").toOption)
    val cases = (today ++ classified).map((label, failure) => (label, failure, FailurePoint.Refused, false)) :+ ("outcome-unknown after the commit", unknown, FailurePoint.AfterCommit, true)
    cases.zipWithIndex.traverse_ { case ((label, failure, point, replayed), i) =>
      val key = s"p:tool$i"; val id = TestSupport.requestId()
      for {
        _ <- s.storage.failures.failNext(StorageOperation.ItemCommit, failure, point)
        (status, failed) <- call(key, id)
        _ = assertEquals((status, toolError(failed)), (200, (Some(true), Some(answer(failure)._2._1), Some(answer(failure)._2._2))), label)
        (again, result) <- call(key, id)
        _ = assertEquals((again, receipt(result)), (200, (Some(1L), Some(replayed))), label)
      } yield ()
    }
  }

  check("a read the store fails is answered by the failure's class, too-large for a unit beyond the store's size bound and unavailable for every other failure, and answers when it is made again: an item, a query of the index, the caller's own credential") { s =>
    val retrieve = Some(Wire.encode(api.RetrieveRequest.codecJson, api.RetrieveRequest("store", api.RetrievalMode.Lexical, Some("p"), false, 0, 10)).noSpaces)
    val reads = Vector[(StorageOperation, String, Option[String], Seq[(String, String)])](
      (StorageOperation.ItemRead, "/api/v1/get", getBody("p:read"), Seq(Host, Bearer)),
      (StorageOperation.IndexRead, "/api/v1/retrieve", retrieve, Seq(Host, Bearer)))
    for {
      _ <- s.put(putBody("p:read", 0, TestSupport.requestId())).map(answer => assertEquals(answer._1.status.code, 200))
      _ <- (for { (operation, path, body, headers) <- reads; (label, failure) <- today ++ classified } yield (operation, path, body, headers, label, failure)).traverse_ {
        case (operation, path, body, headers, label, failure) => for {
          _ <- s.storage.failures.failNext(operation, failure, FailurePoint.Refused)
          failed <- s.send(Method.POST, path, body, headers*)
          _ = assertEquals(refusal(failed), answer(failure), s"$path $label")
          again <- s.send(Method.POST, path, body, headers*)
          _ = assertEquals((again._1.status.code, again._2.contains("p:read")), (200, true), s"$path $label")
        } yield ()
      }
      // A browser session is looked up in the account storage: its unit of work only reads.
      signed <- s.signIn("198.51.100.1")
      cookie = "Cookie" -> signed._1.headers.get(CIString("Set-Cookie")).map(_.head.value).getOrElse(fail("session cookie expected")).takeWhile(_ != ';')
      _ <- (today ++ classified).traverse_ { (label, failure) => for {
        _ <- s.storage.failures.failNext(StorageOperation.AccountRead, failure, FailurePoint.Refused)
        failed <- s.send(Method.POST, "/api/v1/get", getBody("p:read"), Host, Origin, cookie)
        _ = assertEquals(refusal(failed), answer(failure), label)
        again <- s.send(Method.POST, "/api/v1/get", getBody("p:read"), Host, Origin, cookie)
        _ = assertEquals(again._1.status.code, 200, label)
      } yield () }
    } yield ()
  }

  check("a sign-in the store fails sets no session, whether or not it took effect, and is answered by the failure's class: too-large without Retry-After for a unit beyond the store's size bound, unavailable with Retry-After for every other failure; the next sign-in succeeds") { s =>
    val failures = (today ++ classified).map((label, failure) => (label, failure, FailurePoint.Refused)) ++
      Vector((today.head._1 + " after the commit", today.head._2, FailurePoint.AfterCommit), ("outcome-unknown after the commit", unknown, FailurePoint.AfterCommit))
    failures.zipWithIndex.traverse_ { case ((label, failure, point), i) => for {
      // A sign-in is two transactions (owner decision Q266: no password is verified while one is open). The first
      // ends for want of the password's verification and writes nothing; the store fails the second, which decides.
      _ <- s.storage.failures.failAfter(StorageOperation.AccountTransaction, 1, failure, point)
      failed <- s.signIn(s"198.51.100.${10 + i}")
      code = parsed(failed._2).hcursor.downField("error").get[String]("code").toOption
      _ = assertEquals((failed._1.status.code, code, failed._1.headers.get(CIString("Retry-After")).map(_.head.value), failed._1.headers.get(CIString("Set-Cookie")).isEmpty),
        if (beyondBounds(failure)) (413, Some("too-large"), None, true) else (503, Some("unavailable"), Some("5"), true), label)
      again <- s.signIn(s"198.51.100.${10 + i}")
      _ = assertEquals((again._1.status.code, again._1.headers.get(CIString("Set-Cookie")).nonEmpty), (200, true), label)
    } yield () }
  }

  check("a /mcp request whose credential lookup the store fails is answered a JSON-RPC error by the failure's class, too-large for a unit beyond the store's size bound and unavailable for every other failure, at each of its lookups: the credential, the check after the body, the check before delivery; the same request again is answered") { s =>
    /** The tools' list under the bearer `secret`: the status, and the code and the message of a JSON-RPC error. */
    def listed(secret: String): IO[(Int, Option[(Int, String)])] = s.send(Method.POST, "/mcp", Some("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""),
      Host, JsonBody, "Authorization" -> ("Bearer " + secret), "Accept" -> "application/json, text/event-stream").map { answer =>
        val error = parsed(answer._2).hcursor.downField("error")
        answer._1.status.code -> (error.get[Int]("code").toOption, error.get[String]("message").toOption).tupled
      }
    for {
      // An issued token is looked up in the account storage at each check; a configured one is decided without it.
      signed <- s.signIn("198.51.100.2")
      cookie = "Cookie" -> signed._1.headers.get(CIString("Set-Cookie")).map(_.head.value).getOrElse(fail("session cookie expected")).takeWhile(_ != ';')
      issued <- s.send(Method.POST, "/api/account/v1/tokens", Some("""{"name":"mcp","scopes":["api"]}"""), Host, Origin, "Content-Type" -> Ueba.MediaType, cookie, "X-Account-Actor" -> ponygirls.auth.AccountJson.actor("alice"))
      secret = parsed(issued._2).hcursor.get[String]("secret").toOption.getOrElse(fail("an issued token expected, got " + issued._1.status.code))
      healthy <- listed(secret)
      _ = assertEquals(healthy, (200, None))
      _ <- (for { passed <- Vector(0, 1, 2); (label, failure) <- today ++ classified } yield (passed, label, failure)).traverse_ { case (passed, label, failure) => for {
        _ <- s.storage.failures.failAfter(StorageOperation.AccountRead, passed, failure, FailurePoint.Refused)
        failed <- listed(secret)
        _ = assertEquals(failed, (answer(failure)._1, Some((-32000, answer(failure)._2._1))), s"lookup ${passed + 1}, $label")
        again <- listed(secret)
        _ = assertEquals(again, (200, None), s"lookup ${passed + 1}, $label")
      } yield () }
    } yield ()
  }
}
class MemoryStoreFailureHttpTest extends StoreFailureHttpContract(MemoryStorageAdapter)
class PostgresStoreFailureHttpTest extends StoreFailureHttpContract(PostgresStorageAdapter)
class ClickHouseStoreFailureHttpTest extends StoreFailureHttpContract(ClickHouseStorageAdapter)
