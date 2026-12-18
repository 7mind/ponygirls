package chronicle

import cats.effect.IO
import cats.effect.unsafe.IORuntime
import cats.syntax.all.*
import io.circe.Json
import java.nio.file.{Files,Path}
import ponygirls.auth.{AccountFailure,AccountJson,AccountRequest,AttemptLimiter,CookieEffect,IndexingPolicy}
import ponygirls.storage.Store
import ponygirls.testkit.CatsFixture
import scala.concurrent.duration.*

abstract class BrowserAccessContract(choice: Store.AxisChoiceDef) extends StoreAdapterSpec(choice) {
  require(supports(StorePart.Accounts))

  "after the session commits, only completed delivery refunds the sign-in; failure and cancellation keep their slots" in {
    (adapter: StoreAdapter,runtime: IORuntime,fixture: CatsFixture) => configured(adapter.caseBound(90.seconds),fixture) { base =>
      val enabled=AccountFixtures.switchedOn(base).copy(indexingPolicy=IndexingPolicy(defaultEnabled=true,allowOptIn=true,allowOptOut=true))
      try adapter.store(enabled) { store =>
        val auth=store.auth(enabled)
        AccountPlane.resource(auth).use(plane => delivery(auth,plane)).unsafeRunSync()(using runtime)
      } finally Files.delete(Path.of(enabled.accounts.get.keyFile.get))
    }
  }

  private def delivery(auth: Auth,plane: AccountPlane): IO[Unit] = {
    val administrator="a"
    val body=Json.obj("login" -> Json.fromString(administrator),"password" -> Json.fromString(AccountFixtures.password))
    def signIn(client: String,finish: IO[Unit]): IO[Unit] = plane.browser.accountLogin[Unit](client,IO.pure(Right(body)))(
      raw => AccountRequest("POST","/login",Some(raw),Vector.empty,None,None,client),
      raw => IO(AccountJson.decodeLogin(raw)).attemptNarrow[AccountFailure])(
      reply => reply.cookie match {
        case CookieEffect.Set(secret) => IO.uncancelable { _ =>
          IO.blocking(assertEquals(auth.browser(secret).user.id,administrator)) *> finish
        }.map(Right(_))
        case CookieEffect.Keep => fail("the dispatched sign-in did not establish a session")
      },_ => fail("imperative accounts must use the dispatcher")).rethrow.map(answer => assert(answer.isRight))
    def remaining(client: String): IO[Int] = (1 to AttemptLimiter.RequestsPerAddress).toList.traverse { _ =>
      plane.limiter.signIn(client)(_ => IO.unit)(_ => false)
    }.map(_.count(_.isRight))
    val (completed,failed,cancelled)=("192.0.2.31","192.0.2.32","192.0.2.33")
    val stopped=new IllegalStateException("synthetic response writer stopped")
    for {
      _ <- signIn(completed,IO.unit)
      available <- remaining(completed)
      error <- signIn(failed,IO.raiseError(stopped)).attempt
      afterFailure <- remaining(failed)
      outcome <- signIn(cancelled,IO.canceled).start.flatMap(_.join)
      afterCancel <- remaining(cancelled)
    } yield {
      assert(error.left.exists(_ eq stopped))
      assert(outcome.isCanceled)
      assertEquals(available,AttemptLimiter.RequestsPerAddress)
      assertEquals(afterFailure,available-1)
      assertEquals(afterCancel,available-1)
    }
  }
}

final class MemoryBrowserAccessTest extends BrowserAccessContract(Store.Memory)
final class PostgresBrowserAccessTest extends BrowserAccessContract(Store.Postgres)
final class MongoBrowserAccessTest extends BrowserAccessContract(Store.Mongo)
final class ClickHouseBrowserAccessTest extends BrowserAccessContract(Store.ClickHouse)
