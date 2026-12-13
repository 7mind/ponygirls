package chronicle.storage.clickhouse

import cats.effect.{Deferred, IO, Resource}
import cats.effect.unsafe.implicits.global
import cats.syntax.all.*
import chronicle.*
import java.util.concurrent.CountDownLatch
import ponygirls.clickhouse.{ClickHouseFailure, Fault, FaultProxy}
import scala.concurrent.ExecutionContext
import scala.util.Using

final class ClickHouseStoreProcessFaultTest extends ClickHouseAdmissionLoad {
  import ClickHouseSelectedFixture.*

  test("the started binding stays pending until the engine fault and fails with the engine's fault code") {
    ClickHouseFixture { fixture => Using.resource(new FaultProxy(fixture.db.endpoint.uri)) { proxy =>
      val config = settings(Fixtures.config())
      prepare(config, fixture.db.endpoint)
      file(config, fixture.db.endpoint.copy(uri = proxy.uri), None) { path =>
        started(path).use { held =>
          val store = held.value match {
            case found: ClickHouseSelectedStore => found
            case _ => fail("the selected graph opened another store")
          }
          Deferred[IO, Either[Throwable, Nothing]].flatMap { result =>
            // Run the effect through its first suspension before inspecting the result. No wall-clock ordering.
            val suspended = new CountDownLatch(1)
            val oneStep = ExecutionContext.fromExecutor(command => try command.run() finally suspended.countDown())
            val monitor = held.faulted.attempt.flatMap(result.complete).evalOn(oneStep)
            Resource.make(monitor.start)(_.cancel).use { _ =>
              for {
                _ <- IO.interruptible(suspended.await())
                before <- result.tryGet
                _ <- IO(assertEquals(before, None))
                failure <- IO.blocking {
                  val head = store.native.reading(_.head)
                  // Change only the opening read's clock, not the owned server's clock or its committed log.
                  // Keep ClickHouse's query-id header so the engine accepts this as the opening read's reply.
                  proxy.arm(FaultProxy.headRead, Fault.Garble(s"""{"head":$head,"stamp":0}""" + "\n"))
                  intercept[ClickHouseFailure](store.epochs.security())
                }
                after <- result.get
              } yield {
                assertEquals(failure.kind, ClickHouseFailure.Kind.Fault)
                assertEquals(after, Left(failure))
              }
            }
          }
        }.unsafeRunSync()
      }
    }}
  }
}
