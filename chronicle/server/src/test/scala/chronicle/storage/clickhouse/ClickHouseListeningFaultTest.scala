package chronicle.storage.clickhouse

import cats.effect.{IO, Outcome, Resource}
import cats.effect.unsafe.implicits.global
import chronicle.Fixtures
import java.net.{ConnectException, InetSocketAddress}
import java.nio.channels.SocketChannel
import java.util.UUID
import org.http4s.Method
import org.http4s.ember.client.EmberClientBuilder
import ponygirls.clickhouse.{ClickHouseFailure, Fault, FaultProxy}
import scala.util.Using

final class ClickHouseListeningFaultTest extends munit.FunSuite {
  import ClickHouseSelectedFixture.*

  override val munitTimeout = ClickHouseAdapter.LegBound

  test("a fatal engine fault ends the admitted listener and releases the bound disk root") {
    ClickHouseFixture { fixture => filesRoot(fixture.db) { root =>
      val endpoint = fixture.db.endpoint
      val config = settings(Fixtures.config())
      prepare(config, endpoint)
      Using.resource(new FaultProxy(endpoint.uri)) { proxy =>
        file(config, endpoint.copy(uri = proxy.uri), Some(root)) { path =>
          EmberClientBuilder.default[IO].build.use { client =>
            serve(path).use { running =>
              val http = new Listener(running, client)
              for {
                cookie <- http.login()
                _ <- IO.blocking {
                  val head = running.root.selected.native.reading(_.head)
                  // Change only the opening read's clock; Garble preserves ClickHouse's query-id header.
                  proxy.arm(FaultProxy.headRead, Fault.Garble(s"""{"head":$head,"stamp":0}""" + "\n"))
                }
                // Listener.request scopes the exchange. Its response may be interrupted by shutdown.
                _ <- http.request(Method.GET, s"/api/raw/${UUID.randomUUID()}", None, "Cookie" -> cookie).attempt
                _ <- IO(assertEquals(proxy.unused, 0, "the opening-read fault must be consumed"))
                ended <- running.ended
                _ <- IO {
                  ended match {
                    case Outcome.Errored(failure: ClickHouseFailure) => assertEquals(failure.kind, ClickHouseFailure.Kind.Fault)
                    case other => fail(s"expected the serving process to end with a native ClickHouse fault, got $other")
                  }
                }
                _ <- refusesConnection(running.address)
                // Restart on the same database and root before the original use can cancel anything.
                _ <- serve(path).use(fresh => new Listener(fresh, client).login())
              } yield ()
            }
          }.timeout(munitTimeout).unsafeRunSync()
        }
      }
    }}
  }

  private def refusesConnection(address: InetSocketAddress): IO[Unit] =
    Resource.fromAutoCloseable(IO(SocketChannel.open())).use { socket => IO.interruptible {
      intercept[ConnectException](socket.connect(address))
      ()
    }}
}
