package haystack.http

import cats.effect.IO
import cats.syntax.all.*
import haystack.api
import haystack.auth.{Auth, AuthFixtures, ImperativeRuntime}
import haystack.domain.QualifiedId
import haystack.storage.{ClickHouseStorageAdapter, ContractSuite, TestSupport}
import haystack.storage.ClickHouseStorageAdapter.{Observed, Store}
import haystack.storage.clickhouse.HaystackKinds
import io.circe.Json
import java.time.Clock
import org.http4s.{Header, Method, Request, Response, Uri}
import org.http4s.server.websocket.WebSocketBuilder2
import org.typelevel.ci.CIString
import ponygirls.auth.PasswordHasher
import ponygirls.clickhouse.Engines

/** ClickHouse only: what the routes answer when the store refuses or cannot take a unit for a reason only this store
  * has. `StoreFailureHttpContract` states the answers for each class of failure with a storage that fails on demand;
  * here the ClickHouse storage fails by itself: a second server process on the database commits first, the ClickHouse
  * server is away, the ClickHouse server came back. Each is answered as a transient failure of the store is answered
  * today, `503 unavailable`, and the same request sent again is decided anew. */
final class ClickHouseWritersHttpTest extends ContractSuite {
  import AuthFixtures.*
  private val headers = List("Host" -> "ts.test:8445", "Content-Type" -> "application/json", "Authorization" -> ("Bearer " + AliceToken))
  private final class Served(val server: ServerUnderTest, ws: WebSocketBuilder2[IO]) {
    def post(path: String, body: String): IO[(Response[IO], String)] = {
      val request = headers.foldLeft(Request[IO](Method.POST, Uri.unsafeFromString(path)).withEntity(body))((request, header) => request.putHeaders(Header.Raw(CIString(header._1), header._2)))
      server.http.routes(ws).orNotFound(request).flatMap(response => response.as[String].map(response -> _))
    }
    def put(body: String): IO[(Response[IO], String)] = post("/api/v1/put", body)
    def get(key: String): IO[(Response[IO], String)] = post("/api/v1/get", Wire.encode(api.GetRequest.codecJson, api.GetRequest(key, None)).noSpaces)
  }
  /** A server over each store, started as `Main` starts one, with the same configuration. */
  private def served[A](stores: Vector[Store])(body: Vector[Served] => IO[A]): IO[A] = IO.blocking(java.nio.file.Files.createTempDirectory("haystack-clickhouse-writers-")).flatMap { dir =>
    val auth = Auth.load(passwordConfig(dir))
    ImperativeRuntime.resource(Clock.systemUTC(), PasswordHasher.Pbkdf2).use { runtime =>
      stores.traverse(store => (ServerUnderTest.start(store, auth, runtime), WebSocketBuilder2[IO]).mapN(new Served(_, _))).flatMap(body)
    }.guarantee(IO.blocking { java.nio.file.Files.walk(dir).sorted(java.util.Comparator.reverseOrder()).forEach(java.nio.file.Files.delete(_)) })
  }
  private def parsed(text: String): Json = io.circe.parser.parse(text).fold(throw _, identity)
  private def putBody(key: String, title: String, id: String): String =
    Wire.encode(api.PutRequest.codecJson, api.PutRequest(key, api.DocumentPayload(TestSupport.doc(title)), 0, java.util.UUID.fromString(id))).noSpaces
  /** What a failed request says: its status, the failure's code and revision, and `Retry-After`. */
  private def refusal(answer: (Response[IO], String)): (Int, String, Option[Int], Option[String]) = {
    val failure = Wire.decode(api.Failure.codecJson, parsed(answer._2))
    (answer._1.status.code, failure.code, failure.currentRevision, answer._1.headers.get(CIString("Retry-After")).map(_.head.value))
  }
  private val Unavailable = (503, "unavailable", Option.empty[Int], Option.empty[String])
  private def written(answer: (Response[IO], String)): (Int, Option[(Int, Boolean)]) =
    (answer._1.status.code, Option.when(answer._1.status.code == 200)(Wire.decode(api.PutResult.codecJson, parsed(answer._2))).map(result => result.revision -> result.replayed))

  test("of two servers on one database that write one item from the same state, one is answered its revision and the other 503 unavailable, with nothing of its write kept; its request sent again is decided against the revision the first one wrote") {
    run(ClickHouseStorageAdapter.processes(2).use { case (_, stores) => served(stores.map(_._1)) { servers =>
      val (ours, theirs, wire: Observed) = (servers(0), servers(1), stores(1)._2)
      val late = putBody("p:raced", "second", TestSupport.requestId())
      for {
        // The second server's commit has read the head and waits at its first read while the first server commits.
        (arrived, release) <- IO(wire.hold(Observed.kinds(_).contains(HaystackKinds.Write)))
        pending <- theirs.put(late).start
        _ <- IO.blocking(Engines.await(arrived))
        won <- ours.put(putBody("p:raced", "first", TestSupport.requestId()))
        _ <- IO(release.countDown())
        refused <- pending.joinWithNever
        _ = assertEquals((written(won), refusal(refused)), ((200, Some((1, false))), Unavailable))
        current <- theirs.server.storage.items.current(QualifiedId.decodeKey("p:raced"))
        recorded <- stores(1)._1.recordedWrites
        _ = assertEquals((current.map(item => item.revision -> item.document.title), recorded), (Some(1L -> "first"), 1L))
        again <- theirs.put(late)
        _ = assertEquals(refusal(again), (409, "conflict", Some(1), None))
      } yield ()
    } })
  }

  test("while the ClickHouse server is away a read and a write are answered 503 unavailable; once it is back a read answers, the first write of the process is answered 503 once more and writes nothing, and the same request sent again commits") {
    run(ClickHouseStorageAdapter.processes(1).use { case (db, stores) => served(stores.map(_._1)) { servers =>
      val (server, store) = (servers.head, stores.head._1)
      val body = putBody("p:later", "later", TestSupport.requestId())
      for {
        _ <- server.put(putBody("p:held", "held", TestSupport.requestId())).map(answer => assertEquals(answer._1.status.code, 200))
        _ <- IO.blocking(db.server.kill())
        away <- (server.get("p:held"), server.put(body)).tupled
        _ = assertEquals((refusal(away._1), refusal(away._2)), (Unavailable, Unavailable))
        _ <- IO.blocking(db.server.start())
        read <- server.get("p:held")
        // The engine's writer was registered with the server that died: the block of its first unit is refused, and
        // the engine registers again (the engine's README, step 5 of the commit protocol).
        first <- server.put(body)
        current <- server.server.storage.items.current(QualifiedId.decodeKey("p:later"))
        recorded <- store.recordedWrites
        _ = assertEquals((read._1.status.code, refusal(first), current, recorded), (200, Unavailable, None, 1L))
        again <- server.put(body)
        _ = assertEquals(written(again), (200, Some((1, false))))
      } yield ()
    } })
  }
}
