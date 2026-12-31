package manure

import cats.effect.IO
import distage.StandardAxis.World
import io.circe.Json
import java.nio.file.Path
import ponygirls.auth.{AccountEffects,AccountFailure,AccountRules,MemoryAccountRows}
import ponygirls.auth.boundary.{CredentialInputSpec,DigestInputs}
import ponygirls.runtime.RuntimeFailure
import ponygirls.testkit.CatsFixture

abstract class CredentialInputsSpec extends CredentialInputSpec:
  private def users(inputs: DigestInputs) = Vector(UserConfig("alice","human",Vector(TokenRef("api",Path.of(inputs.primary.path))),
    "Alice",login=Some("alice"),passwordHashFile=Some(Path.of(inputs.password.path)),admin=true))

  check("a bearer judgment rereads the password, detects rotation and refuses a missing password before the digest") { (reader,inputs) =>
    def start = new Auth(users(inputs),None,reader)
    val auth = start
    val rows = new MemoryAccountRows
    val tx = new StoreAuthTxn(rows.store(identity,AccountRules.standard,AccountEffects.none),() => (),_ => false,_ => false)
    val read = new StoreAuthReads(rows.reads(AccountRules.standard))
    rows.unit(auth.install(tx))
    def bearer = rows.unit(auth.bearer(read,original).map(_.userId))
    assertEquals(bearer,Some("alice"))
    val rotated = passwordHash()
    inputs.password.put(rotated)
    intercept[DirectoryChanged](bearer)
    assertEquals(rows.unit(auth.current(tx).map(_.passwordHash.contains(rotated))),Vector(true))
    assertEquals(bearer,Some("alice"))
    inputs.password.remove()
    assertEquals(intercept[AccountFailure](start).code,"config")
    assertEquals(intercept[DomainError](bearer).code,"unavailable")
    inputs.primary.remove()
    assertEquals(intercept[DomainError](bearer).code,"unavailable")
    inputs.password.put(rotated)
    assertEquals(bearer,None)
    assertEquals(intercept[RuntimeFailure](start).code,"credential-file")
    inputs.primary.put("malformed")
    assertEquals(intercept[DomainError](start).code,"bad-envelope")
  }

  check("the imperative key is checked at acquisition, not reread at each account check") { (reader,inputs) =>
    val settings = AccountsConfig(true,Some(Path.of(inputs.key.path)),AccountsConfig.defaultSignup,AccountsConfig.defaultEnrollment,"Test",Vector.empty)
    def start = new Auth(users(inputs),Some(settings),reader)
    val before = start
    inputs.key.put(token(5))
    val after = start
    assertEquals(before.imperative.map(a => after.imperative.exists(_.vault.keyId != a.vault.keyId)),Some(true))
    inputs.key.remove()
    assertEquals(before.declared.admins,Set("alice"))
    assertEquals(intercept[AccountFailure](start).code,"config")
  }

final class CredentialInputsDummySpec extends CredentialInputsSpec:
  protected def world = World.Mock
final class CredentialInputsFilesSpec extends CredentialInputsSpec:
  protected def world = World.Real

  "production with storage memory still checks the configured files on every bearer judgment" in {
    (inputs: DigestInputs,fixture: CatsFixture) => fixture.run {
      val user = Json.obj("id" -> Json.fromString("alice"),"type" -> Json.fromString("human"),"login" -> Json.fromString("alice"),
        "passwordHashFile" -> Json.fromString(inputs.password.path),"tokens" -> Json.arr(Json.obj(
          "id" -> Json.fromString("api"),"hashFile" -> Json.fromString(inputs.primary.path))))
      val config = Config.decode(Json.obj("storage" -> Json.fromString("memory"),"files" -> Json.fromString("store"),
        "api_origin" -> Json.fromString("http://127.0.0.1:0"),"loopback_dev" -> Json.True,"content_mode" -> Json.fromString("path"),
        "users" -> Json.arr(user)))
      Main.resources(config).use { services => for
        first <- services.accounts.bearer(original)
        _ <- IO.blocking(inputs.password.remove())
        second <- services.accounts.bearer(original).attempt
        _ <- IO {
          assertEquals(first.map(_.userId),Some("alice"))
          assertEquals(second.left.toOption.collect { case error: DomainError => error.code },Some("unavailable"))
        }
      yield () }
    }
  }
