package manure

import cats.effect.{Deferred,IO,Resource}
import cats.syntax.all.*
import distage.{Activation,ModuleDef}
import distage.StandardAxis.Repo
import izumi.distage.testkit.model.TestConfig
import org.http4s.{Header,Method,Request,Uri}
import org.typelevel.ci.CIString
import ponygirls.testkit.{BackendSpec,CatsFixture}
import scala.concurrent.duration.*

private object RequestPolicyFixture extends ModuleDef:
  val authority = "127.0.0.1:47329"
  val origin = "http://" + authority
  private def serving(config: Config): Resource[IO,Http] =
    Main.resources(config.copy(apiOrigin=ApiOrigin.parse(origin),port=47329,loginRatePerMinutePerIp=1)).map(_.http)
  make[Resource[IO,Http]].tagged(Repo.Dummy).from { () =>
    MemoryLeg.deployment.flatMap(d => serving(d.config.copy(store=StoreConfig.Memory)))
  }
  make[Resource[IO,Http]].tagged(Repo.Prod).from { () => PostgresLeg.deployment.flatMap(d => serving(d.config)) }

abstract class RequestPolicyContract(repo: Repo.AxisChoiceDef) extends BackendSpec:
  override protected def config: TestConfig =
    val base = super.config
    base.copy(activation = base.activation ++ Activation(Repo -> repo),moduleOverrides = base.moduleOverrides ++ RequestPolicyFixture)

  "cancelling an admitted sign-in during its body spends the slot but does not replace the previous session" in {
    (server: Resource[IO,Http],fixture: CatsFixture) => fixture.run(server.use { http =>
      val host = Header.Raw(CIString("Host"),RequestPolicyFixture.authority)
      val login = Request[IO](Method.POST,Uri.unsafeFromString("/api/account/v1/login"))
        .withEntity("""{"login":"owner","password":"fixture-password"}""")
        .putHeaders(host,Header.Raw(CIString("Origin"),RequestPolicyFixture.origin),Header.Raw(CIString("Content-Type"),"application/json"))
      for
        first <- http.app.run(login)
        cookie = first.headers.headers.find(_.name == CIString("Set-Cookie")).map(_.value.takeWhile(_ != ';')).getOrElse(fail("no session"))
        session = Header.Raw(CIString("Cookie"),cookie)
        entered <- Deferred[IO,Unit]
        hold = fs2.Stream.eval(entered.complete(()) *> IO.never[Unit]).drain
        _ <- http.app.run(login.putHeaders(session).withBodyStream(hold)).background.use(_ => entered.get)
        denied <- http.app.run(login.putHeaders(session))
        account <- http.app.run(Request[IO](Method.GET,Uri.unsafeFromString("/api/account/v1")).putHeaders(host,session))
        _ <- IO {
          assertEquals((first.status.code,denied.status.code,account.status.code),(200,429,200))
          assert(!denied.headers.headers.exists(_.name == CIString("Set-Cookie")))
        }
      yield ()
    }.timeout(30.seconds))
  }

final class MemoryRequestPolicyTest extends RequestPolicyContract(Repo.Dummy)
final class PostgresRequestPolicyTest extends RequestPolicyContract(Repo.Prod)
