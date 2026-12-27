package chronicle

import cats.effect.{IO, Resource}
import cats.syntax.all.*
import chronicle.plugins.StoreModules
import distage.{Activation, Module, ModuleDef, Tag}
import io.circe.Json
import izumi.distage.model.exceptions.runtime.ProvisioningException
import izumi.distage.testkit.model.TestConfig
import java.nio.file.{Files, Path}
import ponygirls.auth.{AccountFailure, AccountJson, Secrets}
import ponygirls.auth.sso.{IdentityProviders, SignInProviders}
import ponygirls.runtime.{CheckedIO, RuntimeFailure}
import ponygirls.storage.Store
import ponygirls.testkit.{BackendSpec, CatsFixture}
import zio.ZIO

private[chronicle] final class PasswordFixture(root: Path) {
  val first = UserConfig("z", "first", root.resolve("first").toString, enabled = true, admin = false)
  val second = UserConfig("a", "second", root.resolve("second").toString, enabled = true, admin = true)
  val disabled = first.copy(id = "d", login = "disabled", enabled = false)
  val invalid = disabled.copy(passwordHashFile = root.resolve("malformed").toString)
  val missing = second.copy(passwordHashFile = root.resolve("absent").toString)
  val firstPassword = Secrets.generate()
  val secondPassword = Secrets.generate()
  private def hash(value: String): PasswordHashes.Hash = {
    val chars = value.toCharArray
    try new PasswordHashes.Hash(Password.hash(chars)) finally java.util.Arrays.fill(chars, '\u0000')
  }
  val supplied = new PasswordHashes.Supplied(Map(
    Path.of(first.passwordHashFile) -> hash(firstPassword),
    Path.of(second.passwordHashFile) -> hash(secondPassword),
    Path.of(invalid.passwordHashFile) -> new PasswordHashes.Hash("not-a-hash")
  ))
  private val unused = root.resolve("unused").toString
  private val endpoint = "http://127.0.0.1:1/unused"
  val config = Config("127.0.0.1", 8448, "http://127.0.0.1:8448", false, "jdbc:postgresql://127.0.0.1:1/unused", "unused", unused,
    List(first, disabled, second), 8388608, 16, 4194304, 10000, 43200,
    ModelConfig(endpoint, "model", "v1", unused, 1, 65536, AnnotationRequestPolicy("strict-json-schema:responseTokens2048", 2048, Json.obj())),
    EmbeddingConfig(endpoint, "embed", "v1", unused, 1, 65536, 3, "query: ", "passage: ", false), false, Nil,
    IndexingCapacity.defaults, Fixtures.databaseLimits, None, 8388608, Config.defaultIndexingBudgetBytes, None)
  config.validate()
}

abstract class PasswordHashesContract extends BackendSpec {
  protected def input: PasswordInput.AxisChoiceDef
  protected def fixture: Resource[IO, PasswordFixture]

  override protected def config: TestConfig = {
    val base = super.config
    base.copy(activation = base.activation ++ Store.activation(Store.Memory) ++ PasswordInput.activation(input),
      // The process's identity providers are a Cats resource in the production graph, which this graph, under another
      // effect, cannot acquire itself: it is given them as it is given its fixture.
      moduleOverrides = base.moduleOverrides ++ StoreModules.production.overriddenBy(new ModuleDef {
        make[SignInProviders[CheckedIO]].fromResource((cats: CatsFixture) => cats.managed(IdentityProviders.resource))
      }) ++ new ModuleDef {
        make[PasswordFixture].fromResource((cats: CatsFixture) => cats.managed(fixture))
        make[Config].from((f: PasswordFixture) => f.config)
        make[PasswordHashes.Supplied].from((f: PasswordFixture) => f.supplied)
      })
  }

  "the archive and account directory preserve declaration order, flags and shared references" in {
    (f: PasswordFixture, declaration: ArchiveDeclaration, auth: Auth) => ZIO.attemptBlocking {
      val users = declaration.users
      assertEquals(users.map(u => (u.id, u.login, u.enabled, u.admin)), f.config.users.map(u => (u.id, u.login, u.enabled, u.admin)))
      assertEquals(auth.declared.users.map(_.id).toList, users.map(_.id))
      assertEquals(auth.declared.admins, Set(f.second.id))
      users.zip(auth.declared.users).foreach { (installed, local) =>
        val agrees = local.passwordHash.contains(installed.credential)
        assert(agrees)
      }
      val shared = users.filter(u => u.id == f.first.id || u.id == f.disabled.id).map(_.credential).distinct.size
      assertEquals(shared, 1)
      val hashes = f.supplied.byReference.values.toList
      val rendered = s"${f.config} ${f.supplied} $hashes $users ${auth.declared}"
      val leaked = hashes.exists(h => rendered.contains(h.encoded)) || rendered.contains(f.firstPassword) || rendered.contains(f.secondPassword)
      assert(!leaked)
    }
  }

  "an invalid disabled credential and a missing reference abort in the order encountered" in {
    (f: PasswordFixture, source: PasswordHashes) => ZIO.attemptBlocking {
      def resolve(users: UserConfig*) = DeclaredUsers.load(f.config.copy(users = users.toList), source)
      assertEquals(intercept[DomainError](resolve(f.first, f.invalid, f.missing)).code, "config")
      assertEquals(intercept[RuntimeFailure](resolve(f.first, f.missing, f.invalid)).code, "credential-file")
    }
  }

  private def unauthorized(effect: IO[?]): IO[Unit] = effect.attempt.map {
    case Left(DomainError("unauthorized", _)) => ()
    case Left(error) => throw error
    case Right(_) => fail("the invalid credential was accepted")
  }

  "each enabled user needs its own password and a caller must stay live under its actor" in {
    (f: PasswordFixture, lifecycle: ArchiveLifecycle, declaration: ArchiveDeclaration, auth: Auth, runs: RunAuthorization, cats: CatsFixture) =>
      cats.run(IO.blocking(lifecycle.start(declaration, _ => ())) *> AccountPlane.resource(auth).use { plane =>
        def login(user: UserConfig, password: String): IO[Identity] =
          plane.limiter.signIn("192.0.2.1")(attempt => plane.gate.run(IO.blocking(auth.accountLogin(attempt, user.login, password)._2)))(_.isDefined)
            .flatMap(answer => IO.blocking(auth.browser(answer.toOption.flatten.getOrElse(fail("sign-in not admitted")))))
        for {
          _ <- unauthorized(login(f.first, f.secondPassword))
          _ <- unauthorized(login(f.disabled, f.firstPassword))
          first <- login(f.first, f.firstPassword)
          second <- login(f.second, f.secondPassword)
          stamp <- runs.capture(first)
          _ <- IO.blocking {
            assertEquals(first.user.id, f.first.id)
            assertEquals(second.user.id, f.second.id)
            assertEquals(intercept[AccountFailure](auth.accountLogout(first, Vector(AccountJson.actor(second.user.id)))).code, "conflict")
          }
          current <- runs.verify(stamp)
          _ <- IO.blocking(auth.accountLogout(first, Vector(AccountJson.actor(first.user.id))))
          _ <- unauthorized(runs.verify(stamp))
        } yield assertEquals(current.user.id, first.user.id)
      })
  }
}

final class DummyPasswordHashesTest extends PasswordHashesContract {
  protected def input = PasswordInput.InMemory
  protected def fixture = Resource.eval(IO.blocking(new PasswordFixture(Path.of("/unmaterialized"))))

  private def requiresBoth[A: Tag](name: String, graph: Module, partial: Activation): Unit = name in {
    (f: PasswordFixture, cats: CatsFixture) => cats.run {
      val module = graph ++ new ModuleDef {
        make[Config].fromValue(f.config)
        make[PasswordHashes.Supplied].fromValue(f.supplied)
      }
      def acquire(selected: Activation) = ChronicleInjector().produceGet[A](module, selected).use(_ => IO.unit)
      for {
        _ <- acquire(Store.activation(Store.Memory) ++ PasswordInput.activation(input))
        refused <- acquire(partial).attempt
      } yield refused match {
        case Right(_) => fail("the dummy was provisioned with one axis unset")
        case Left(failure: ProvisioningException) =>
          assert(failure.getSuppressed.exists { case DomainError("config", _) => true; case _ => false })
          ()
        case Left(other) => throw other
      }
    }
  }

  requiresBoth[ArchiveDeclaration]("in-memory passwords cannot implicitly select memory storage",
    StoreModules.production, PasswordInput.activation(input))
  // With the memory module alone there is no competing file binding to make an omitted choice ambiguous.
  requiresBoth[PasswordHashes]("memory storage cannot implicitly select in-memory passwords",
    plugins.MemoryStore, Store.activation(Store.Memory))

  "the in-memory password source requires the memory store and loopback listener" in { (f: PasswordFixture, cats: CatsFixture) => cats.run {
    def acquire(store: Store.AxisChoiceDef, settings: Config, choice: PasswordInput.AxisChoiceDef) = {
      val module = StoreModules.production ++ new ModuleDef {
        make[Config].fromValue(settings)
        make[PasswordHashes.Supplied].fromValue(f.supplied)
      }
      ChronicleInjector().produceGet[ArchiveDeclaration](module, Store.activation(store) ++ PasswordInput.activation(choice)).use(_ => IO.unit)
    }
    for {
      _ <- acquire(Store.Memory, f.config, input)
      _ <- acquire(Store.Postgres, f.config, PasswordInput.Files)
      persistent <- acquire(Store.Postgres, f.config, input).attempt
      external <- acquire(Store.Memory, f.config.copy(listenHost = "0.0.0.0", allowInsecureHttp = true), input).attempt
    } yield {
      assert(persistent.left.exists(_.isInstanceOf[ProvisioningException]))
      assert(external.left.exists(_.getSuppressed.exists { case DomainError("config", _) => true; case _ => false }))
      ()
    }
  }}
}

final class FilePasswordHashesTest extends PasswordHashesContract {
  protected def input = PasswordInput.Files
  protected def fixture: Resource[IO, PasswordFixture] = for {
    root <- Resource.make(IO.blocking(Files.createTempDirectory("chronicle-credentials-")))(dir => IO.blocking(Files.delete(dir)))
    inputs <- Resource.eval(IO.blocking(new PasswordFixture(root)))
    _ <- inputs.supplied.byReference.toList.traverse_ { (path, hash) =>
      Resource.make(IO.blocking(Files.createFile(path)))(p => IO.blocking(Files.delete(p)))
        .evalMap(p => IO.blocking(Files.writeString(p, hash.encoded + "\r\n")))
    }
  } yield inputs

  "without imperative accounts the process reads on first use only, but a new installation reads again" in {
    (f: PasswordFixture, declaration: ArchiveDeclaration, auth: Auth) => ZIO.attemptBlocking {
      val path = Path.of(f.first.passwordHashFile)
      val replacement = f.supplied.byReference(Path.of(f.second.passwordHashFile))
      Files.writeString(path, replacement.encoded)
      val admitted = auth.declared
      val changed = admitted.users.find(_.id == f.first.id).flatMap(_.passwordHash).contains(replacement.encoded)
      assert(changed)
      Files.writeString(path, "not-a-hash")
      assertEquals(intercept[DomainError](declaration.users).code, "config")
      assertEquals(auth.declared, admitted)
    }
  }
}
