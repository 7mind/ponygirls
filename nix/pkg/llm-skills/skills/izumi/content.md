# izumi: the application stack for Scala

Use izumi as one design for a whole application, not as a DI container
plus a logger. Its libraries are the parts of that design:

- **BIO**: components are written in tagless final style over a bifunctor
  `F[+_, +_]`, and their errors are typed.
- **distage**: the object graph is declared, planned and checked;
  implementations are chosen by activation axes.
- **distage-framework**: entrypoints are roles of one launcher.
- **distage-testkit**: tests take components from the same graph and run on
  dummies and on real implementations.
- **logstage**: structured logs through an injected `LogIO2[F]`.

Classes written against `zio.IO` or `cats.effect.IO`, a hand-written `main`
and munit tests, with a `ModuleDef` and an `IzLogger` added, have not used
the stack. The design this skill implements is `dual-tests-driven-design`:
read it for the reasons and the order of work; `dual-tests` and
`constructive-test-taxonomy` cover the tests.

The code of sections 3, 6 and 8 comes from two projects that compile and
pass their tests with izumi 1.2.25 and ZIO 2.1 on Scala 2.13.18, 3.3.7 and
3.9.0 (JDK 21, sbt 1.12): the named files are unchanged, the two-line
excerpt of section 6 is annotated. Every form listed in sections 4, 5 and
9 was compiled as written. Other versions are not covered, and Scala 3.10.0
is known not to work (section 10).

## 1. When this applies

- **A new application or service** (something with an entrypoint of its
  own): the full shape of section 2, unless the owner named another stack.
  This holds in a repository whose other services are written differently
  too: a new service is new code, and it does not copy its neighbours'
  style. Say at the start and in the report that it differs from them. A
  request that names any of "izumi", "distage", "logstage" or "BIO" means
  all of section 2, not the one library that was named.
- **The new service has to use shared code of the repository that is tied
  to another shape** (a common runtime written against `cats.effect.IO`,
  a house test harness): a conflict to settle before writing. Say what
  the shape would be, what blocks it and what the options are, and let
  the owner choose. Until there is an answer, do what the next item says.
- **A change inside existing code that uses izumi in part or not at all**
  (distage modules over a concrete effect, no roles, another test
  framework), a new module or component of an existing application
  included: do not convert it unasked; a method added to an existing class
  follows the class. For the components you add, do the parts that need no
  migration:
  an interface per component, a dummy in the main sources for every new
  integration point, axis-tagged bindings, one abstract suite run on both
  implementations, typed errors. A component written against `F[+_, +_]`
  can be bound at the project's own bifunctor
  (`make[X[zio.IO]].from[X.Impl[zio.IO]]`), so new code stays polymorphic
  where ZIO is the runtime. Where the runtime is `cats.effect.IO`, write
  new components over `F[_]` with cats-effect typeclasses (variant
  `monofunctor-tagless` of distage-example), not against `IO` itself.
  Report what the project lacks (roles, testkit, BIO) as a proposal.
- **A project that already has this shape**: keep it.
- **Delegating**: a subagent inherits no skill. Pass it this skill and
  `dual-tests-driven-design`, and put section 2 into its acceptance
  criteria. "Use izumi" in a brief gets a `ModuleDef` and nothing else.
- **Versions**: what the project pins; for a new project the latest stable
  izumi (1.2.25 when this was written; `1.3.0-Mx` are milestones) with one
  of the Scala versions named above.

## 2. The shape, and what "done" means

1. **Interfaces over `F[+_, +_]`.** Every component of the domain and
   every integration point is a `trait X[F[+_, +_]]` whose effectful
   methods return `F[E, A]`. `E` is a closed domain error type; `Nothing`
   when the caller has nothing to handle. Signatures that a framework or a
   library fixes keep their types: a role's `start`, an `HttpRoutes`, an
   adapter of a cats-effect library over `F[_]`.
2. **Polymorphic implementations.**
   `final class Impl[F[+_, +_]: Error2](deps...) extends X[F]`, with the
   weakest BIO typeclasses that compile. No `zio.*`, `cats.effect.IO`,
   `Task` or `Future` in a component.
3. **The effect type is named only at the edges**: the launcher
   (`RoleAppMain.LauncherBIO[zio.IO]`), the plugins
   (`include(modules.x[zio.IO])`, a docker module) and the tests
   (`Spec2[zio.IO]`).
4. **Errors are values.** No `throw` for an expected outcome. A library's
   exception is caught in the integration point and becomes a typed error
   when the logic reacts to it, a defect (`orTerminate`, `F.terminate`)
   when it does not.
5. **distage wires.** `make[X[F]].from[X.Impl[F]]`; constructors and
   context bounds are filled from the graph. No component receives its
   dependencies through a hand-written `new` (a `Lifecycle` may construct
   the value it manages), no stateful `object`, resources are `Lifecycle`s.
6. **Every integration point has a `Dummy` and a real implementation**,
   both in `src/main`, both always bound, each tagged with an axis choice
   (`Repo.Dummy`/`Repo.Prod`, `World.Mock`/`World.Real`, or an axis of the
   application).
7. **Entrypoints are roles** (`RoleService`, `RoleTask`) started by a
   `RoleAppMain.LauncherBIO`. No `def main`, no argument parsing of your
   own, no `App`.
8. **Logs are `LogIO2[F]`**, a constructor parameter. Configuration is
   case classes bound with `makeConfig`.
9. **Tests are distage-testkit suites** (`Spec2[F]`): abstract, taking
   components as arguments, with one final class per environment
   (`...Dummy`, `...Prod`), and a `SpecWiring` for the launcher.
10. **The application starts with every integration point on its dummy**,
    one `-u` for each axis it uses:
    `sbt -batch "runMain app.Launcher -u repo:dummy -u world:mock :all-roles"`
    (`:all-roles` starts every service role).

Before reporting the work as done, run these in the module and read what
they print. Each line says what to expect; the hits are places to look at,
not a proof.

```bash
rg -n 'zio\.|cats\.effect\.(IO|\{[^}]*\bIO\b)|\bFuture\b' src/main   # only the launcher and the plugin files
rg -n '\bthrow\b|IzLogger|LoggerFactory|def main\(|@main\b|extends App\b' src/main   # nothing
rg -n 'munit|zio\.test|AnyFunSuite|AnyWordSpec|[Mm]ockito|\bmock\[' src/test   # nothing
rg -n 'Dummy' src/main   # a dummy of every integration point, next to its interface, and its binding
rg -n 'tagged\(|tag\(' src/main   # both implementations of every integration point (a module-level `tag` covers its module)
sbt -batch test   # the dummy leg green; the real leg green, or cancelled and reported with the reason
```

## 3. The skeleton

A complete small service: an HTTP API over business logic over one
integration point. Copy the structure, not the domain. It is one sbt module
and one package for brevity; a real project keeps `api`, `services`, `repo`
and `plugins` in packages of their own.

### 3.1 Build and configuration

```scala
// build.sbt (with project/build.properties: sbt.version=1.12.11)
val izumi = "1.2.25" // the latest stable release; 1.3.0-Mx are milestones

scalaVersion := "3.3.7" // izumi 1.2.25 was verified with 3.3.7, 3.9.0 and 2.13.18 on JDK 21; with 3.10.0 a PluginDef does not compile
name         := "shortener"
organization := "example"
version      := "0.1.0"

libraryDependencies ++= Seq(
  "io.7mind.izumi" %% "distage-core"              % izumi, // DI
  "io.7mind.izumi" %% "distage-framework"         % izumi, // roles, launcher, compile-time checks
  "io.7mind.izumi" %% "distage-extension-config"  % izumi, // typed config
  "io.7mind.izumi" %% "logstage-adapter-slf4j"    % izumi, // library logs go through logstage
  "io.7mind.izumi" %% "distage-testkit-scalatest" % izumi % Test,
  "dev.zio"        %% "zio"                       % "2.1.26", // the runtime F is pinned to at the edges
  "dev.zio"        %% "zio-interop-cats"          % "23.1.0.13", // cats-effect instances for http4s, doobie, fs2
  "org.http4s"     %% "http4s-dsl"                % "0.23.34",
  "org.http4s"     %% "http4s-ember-server"       % "0.23.34",
)

scalacOptions ++= (CrossVersion.partialVersion(scalaVersion.value) match {
  case Some((3, minor)) => // distage's documentation requires -Yretain-trees on Scala 3
    Seq("-Yretain-trees", if (minor >= 5) "-Xkind-projector:underscores" else "-Ykind-projector:underscores")
  case _ =>
    Seq("-Xsource:3", "-P:kind-projector:underscore-placeholders")
})
libraryDependencies ++= (CrossVersion.partialVersion(scalaVersion.value) match {
  case Some((2, _)) => Seq(compilerPlugin("org.typelevel" % "kind-projector" % "0.13.4" cross CrossVersion.full))
  case _            => Seq.empty
})
// read by izumi's artifact macros; without them the compiler prints info lines ("Undefined macro parameter")
scalacOptions ++= Seq("product-name" -> name.value, "product-version" -> version.value, "product-group" -> organization.value, "sbt-version" -> sbtVersion.value)
  .map { case (k, v) => s"-Xmacro-settings:$k=$v" }
```

```hocon
# src/main/resources/common-reference.conf
shortener { slugSpace = 2176782336, maxAttempts = 5 }
http { port = 8080 }
links { dir = "./links" }
logger { levels = {}, json = false }
```

### 3.2 Model: data and expected errors

```scala
// src/main/scala/shortener/model.scala
package shortener

/** A slug is made only here, so every `Slug` in the system is a short lower-case alphanumeric string. */
final class Slug private (val value: String) extends AnyVal {
  override def toString: String = s"Slug($value)"
}
object Slug {
  def parse(raw: String): Option[Slug] = if (raw.matches("[0-9a-z]{1,13}")) Some(new Slug(raw)) else None
  def fromNumber(n: Long): Slug = new Slug(java.lang.Long.toString(n & Long.MaxValue, 36))
}
final case class Url(value: String) extends AnyVal

/** What `shorten` can end with besides a slug: expected domain outcomes, closed. */
sealed trait ShortenError
object ShortenError {
  final case class InvalidUrl(raw: String) extends ShortenError
  case object SlugSpaceExhausted extends ShortenError
}
final case class SlugNotFound(slug: Slug)
final case class SlugTaken(slug: Slug)

final case class ShortenerCfg(slugSpace: Long, maxAttempts: Int)
final case class HttpCfg(port: Int)
final case class LinksCfg(dir: String)
```

### 3.3 An integration point: interface, dummy, real implementation

```scala
// src/main/scala/shortener/Links.scala
package shortener

import distage.Lifecycle
import izumi.distage.model.provisioning.IntegrationCheck
import izumi.functional.bio.{BlockingIO2, Error2, F, IO2, Primitives2}
import izumi.fundamentals.platform.integration.ResourceCheck

import java.nio.charset.StandardCharsets.UTF_8
import java.nio.file.{FileAlreadyExistsException, Files as JFiles, NoSuchFileException, Path, StandardOpenOption}

/** Integration point: where links are kept. Narrow and dumb; the decisions are in `Shortener`. */
trait Links[F[+_, +_]] {
  def put(slug: Slug, url: Url): F[SlugTaken, Unit]
  def get(slug: Slug): F[Nothing, Option[Url]]
}

object Links {

  /** In-memory implementation, in the main sources: tests, local runs and the product simulation use it. */
  final class Dummy[F[+_, +_]: Error2: Primitives2]
    extends Lifecycle.LiftF[F[Nothing, _], Links[F]](for {
      state <- F.mkRef(Map.empty[Slug, Url])
    } yield new Links[F] {
      override def put(slug: Slug, url: Url): F[SlugTaken, Unit] =
        state
          .modify(links => if (links.contains(slug)) (false, links) else (true, links.updated(slug, url)))
          .flatMap(inserted => F.unless(inserted)(F.fail(SlugTaken(slug))))

      override def get(slug: Slug): F[Nothing, Option[Url]] =
        state.get.map(_.get(slug))
    })

  /** Real implementation: one file per slug. An expected outcome becomes a typed error, anything else is a defect. */
  final class Files[F[+_, +_]: IO2](dir: LinksDir, blocking: BlockingIO2[F]) extends Links[F] with IntegrationCheck[F[Throwable, _]] {
    private def file(slug: Slug): Path = dir.path.resolve(s"link-${slug.value}")

    override def put(slug: Slug, url: Url): F[SlugTaken, Unit] =
      blocking
        .syncBlocking(JFiles.write(file(slug), url.value.getBytes(UTF_8), StandardOpenOption.CREATE_NEW))
        .void
        .catchAll {
          case _: FileAlreadyExistsException => F.fail(SlugTaken(slug))
          case defect                        => F.terminate(defect)
        }

    override def get(slug: Slug): F[Nothing, Option[Url]] =
      blocking
        .syncBlocking(Option(Url(new String(JFiles.readAllBytes(file(slug)), UTF_8))))
        .catchAll {
          case _: NoSuchFileException => F.pure(None)
          case defect                 => F.terminate(defect)
        }

    /** Checked when this is provisioned, before anything uses it. A returned failure stops the application and cancels a test. */
    override def resourcesAvailable(): F[Throwable, ResourceCheck] = F.sync {
      if (JFiles.isDirectory(dir.path) && JFiles.isWritable(dir.path) && JFiles.isExecutable(dir.path)) ResourceCheck.Success()
      else ResourceCheck.ResourceUnavailable(s"${dir.path} is not a directory in which files can be created and opened", None)
    }
  }

}

final case class LinksDir(path: Path)
object LinksDir {
  /** The managed scene of this integration point: a directory that the run creates for itself. */
  final class Temporary[F[+_, +_]: IO2]
    extends Lifecycle.Make[F[Throwable, _], LinksDir](
      F.syncThrowable(LinksDir(JFiles.createTempDirectory("links")))
    )(dir => F.sync(dir.path.toFile.listFiles().foreach(_.delete())) *> F.sync(dir.path.toFile.delete()).void)
}
```

### 3.4 Business logic

```scala
// src/main/scala/shortener/Shortener.scala
package shortener

import izumi.functional.bio.{Entropy2, Error2, F}
import logstage.LogIO2

import java.net.URI
import scala.util.Try

/** Business logic. One implementation; every dependency is an interface or a capability. */
trait Shortener[F[+_, +_]] {
  def shorten(raw: String): F[ShortenError, Slug]
  def resolve(slug: Slug): F[SlugNotFound, Url]
}

object Shortener {

  final class Impl[F[+_, +_]: Error2](
    links: Links[F],
    entropy: Entropy2[F],
    cfg: ShortenerCfg,
    log: LogIO2[F],
  ) extends Shortener[F] {

    override def shorten(raw: String): F[ShortenError, Slug] =
      for {
        url  <- F.fromEither(validate(raw))
        slug <- allocate(url, cfg.maxAttempts)
        _    <- log.info(s"Shortened $url to $slug")
      } yield slug

    override def resolve(slug: Slug): F[SlugNotFound, Url] =
      links.get(slug).fromOption(SlugNotFound(slug))

    private def allocate(url: Url, attemptsLeft: Int): F[ShortenError, Slug] =
      if (attemptsLeft <= 0) F.fail(ShortenError.SlugSpaceExhausted)
      else
        for {
          n        <- entropy.nextLong(cfg.slugSpace)
          candidate = Slug.fromNumber(n)
          slug     <- links.put(candidate, url).as(candidate).catchAll {
            (taken: SlugTaken) =>
              log.debug(s"Collision on ${taken.slug}, $attemptsLeft attempts left") *> allocate(url, attemptsLeft - 1)
          }
        } yield slug

    private def validate(raw: String): Either[ShortenError, Url] =
      Try(new URI(raw)).toOption
        .filter(uri => uri.getRawAuthority != null && Option(uri.getScheme).map(_.toLowerCase).exists(Set("http", "https")))
        .map(_ => Url(raw))
        .toRight(ShortenError.InvalidUrl(raw))
  }

}
```

### 3.5 The HTTP edge: a cats-effect library inside BIO code

```scala
// src/main/scala/shortener/http.scala
package shortener

import cats.effect.Async
import cats.syntax.all.*
import com.comcast.ip4s.Port
import distage.Lifecycle
import fs2.io.net.Network
import izumi.functional.bio.{Async2, F, Fork2, Primitives2}
import org.http4s.dsl.Http4sDsl
import org.http4s.ember.server.EmberServerBuilder
import org.http4s.headers.Location
import org.http4s.server.Server
import org.http4s.{HttpRoutes, Uri}

trait HttpApi[F[+_, +_]] {
  def http: HttpRoutes[F[Throwable, _]]
}

/** Transport edge: typed domain errors become responses here. No decisions. */
final class ShortenerApi[F[+_, +_]: Async2: Fork2: Primitives2](
  dsl: Http4sDsl[F[Throwable, _]],
  shortener: Shortener[F],
) extends HttpApi[F] {
  import dsl.*
  import izumi.functional.bio.catz.* // cats-effect instances for F[Throwable, _], derived from the BIO ones

  override def http: HttpRoutes[F[Throwable, _]] = HttpRoutes.of {
    case req @ POST -> Root / "links" =>
      req.as[String].flatMap {
        raw =>
          shortener.shorten(raw.trim).attempt.flatMap {
            case Right(slug)                           => Created(slug.value)
            case Left(ShortenError.InvalidUrl(bad))    => BadRequest(s"not an http(s) url: $bad")
            case Left(ShortenError.SlugSpaceExhausted) => ServiceUnavailable("no free slug")
          }
      }
    case GET -> Root / "links" / raw =>
      Slug.parse(raw) match {
        case None => NotFound() // what cannot be a slug is not looked up
        case Some(slug) =>
          shortener.resolve(slug).attempt.flatMap {
            case Right(url) => F.fromEither(Uri.fromString(url.value)).flatMap(uri => SeeOther(Location(uri)))
            case Left(_)    => NotFound()
          }
      }
  }
}

final case class HttpServer(server: Server)
object HttpServer {
  /** A cats-effect resource as a graph component. `Async[F[Throwable, _]]` comes from the graph (zio-interop-cats). */
  final class Impl[F[+_, +_]](apis: Set[HttpApi[F]], cfg: HttpCfg)(implicit async: Async[F[Throwable, _]])
    extends Lifecycle.Of[F[Throwable, _], HttpServer](Lifecycle.fromCats {
      EmberServerBuilder
        .default(using async, Network.forAsync)
        .withHttpApp(apis.map(_.http).toList.foldK.orNotFound)
        .withPort(Port.fromInt(cfg.port).get)
        .build
        .map(HttpServer(_))
    })
}
```

### 3.6 Roles and the launcher

```scala
// src/main/scala/shortener/roles.scala
package shortener

import distage.Lifecycle
import distage.plugins.PluginConfig
import izumi.distage.roles.RoleAppMain
import izumi.distage.roles.model.{RoleDescriptor, RoleService, RoleTask}
import izumi.functional.bio.{Applicative2, Error2, F}
import izumi.fundamentals.platform.cli.model.EntrypointArgs
import izumi.fundamentals.platform.cli.model.schema.{ParserDef, RoleParserSchema}
import logstage.LogIO2

import scala.annotation.unused

/** `:shortener`, a service. A launched role is a root of the graph: only what it depends on, directly or not, gets built. */
final class ShortenerRole[F[+_, +_]: Applicative2](
  @unused api: ShortenerApi[F],
  @unused server: HttpServer,
  log: LogIO2[F],
) extends RoleService[F[Throwable, _]] {
  override def start(roleParameters: EntrypointArgs): Lifecycle[F[Throwable, _], Unit] =
    Lifecycle.liftF(log.info("Shortener API started"))
}
object ShortenerRole extends RoleDescriptor {
  final val id = "shortener"
}

/** `:import -- url...`, a one-shot task. */
final class ImportRole[F[+_, +_]: Error2](shortener: Shortener[F], log: LogIO2[F]) extends RoleTask[F[Throwable, _]] {
  override def start(roleParameters: EntrypointArgs): F[Throwable, Unit] =
    F.traverse_(roleParameters.freeArgs) {
      raw => shortener.shorten(raw).redeem(err => log.warn(s"Skipped $raw: $err"), slug => log.info(s"Imported $raw as $slug"))
    }
}
object ImportRole extends RoleDescriptor {
  final val id = "import"
  override def parserSchema: RoleParserSchema = RoleParserSchema(id, ParserDef.Empty, Some("shorten the given urls"), None, freeArgsAllowed = true)
}

/** The launcher: one of the three places that name the effect type. */
object Launcher extends RoleAppMain.LauncherBIO[zio.IO] {
  override protected def pluginConfig: PluginConfig = PluginConfig.const(List(ShortenerPlugin))
}
```

### 3.7 Wiring

```scala
// src/main/scala/shortener/ShortenerPlugin.scala
package shortener

import distage.StandardAxis.{Repo, Scene}
import distage.config.ConfigModuleDef
import distage.{ModuleDef, TagKK}
import izumi.distage.plugins.PluginDef
import izumi.distage.roles.bundled.BundledRolesModule
import izumi.distage.roles.model.definition.RoleModuleDef
import izumi.fundamentals.platform.versions.Version
import org.http4s.dsl.Http4sDsl

import java.nio.file.Paths

/** The wiring. Modules stay polymorphic; the effect type is chosen in the `include` lines. */
object ShortenerPlugin extends PluginDef {
  include(modules.roles[zio.IO])
  include(modules.app[zio.IO])
  include(modules.links[zio.IO])
  include(modules.configs)

  object modules {
    def roles[F[+_, +_]: TagKK]: RoleModuleDef = new RoleModuleDef {
      makeRole[ShortenerRole[F]]
      makeRole[ImportRole[F]]
      include(BundledRolesModule[F[Throwable, _]](version = Version.parse("0.1.0"))) // :help :configwriter :all-roles :all-tasks
    }

    def app[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
      make[Shortener[F]].from[Shortener.Impl[F]] // constructor and context bounds are filled from the graph
      make[ShortenerApi[F]]
      many[HttpApi[F]].weak[ShortenerApi[F]] // in the set only when a role needs this API
      makeTrait[Http4sDsl[F[Throwable, _]]]
      make[HttpServer].fromResource[HttpServer.Impl[F]]
    }

    def links[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
      // both implementations are always declared; an activation picks one, the other is not even constructed
      make[Links[F]].tagged(Repo.Dummy).fromResource[Links.Dummy[F]]
      make[Links[F]].tagged(Repo.Prod).from[Links.Files[F]]
      // who provides what the real implementation needs: the environment, or the run itself
      make[LinksDir].tagged(Scene.Provided).from((cfg: LinksCfg) => LinksDir(Paths.get(cfg.dir)))
      make[LinksDir].tagged(Scene.Managed).fromResource[LinksDir.Temporary[F]]
    }

    val configs: ConfigModuleDef = new ConfigModuleDef {
      makeConfig[ShortenerCfg]("shortener")
      makeConfig[HttpCfg]("http")
      makeConfig[LinksCfg]("links")
    }
  }
}
```

### 3.8 Tests

```scala
// src/test/scala/shortener/tests.scala
package shortener

import distage.StandardAxis.Repo
import distage.plugins.PluginConfig
import distage.{Activation, DIKey}
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.{AssertIO2, Spec2, SpecWiring}
import izumi.functional.bio.{Entropy2, Error2}
import zio.IO

/** The test base: the last place that names the effect type. Same plugins as the launcher. */
abstract class ShortenerSpec extends Spec2[IO] with AssertIO2[IO] {
  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.const(List(ShortenerPlugin)),
    // built once per environment and shared by all its suites, with everything it depends on
    memoizationRoots = Set(DIKey[Links[IO]]),
  )
}
// the default test activation is mode:test repo:prod world:real scene:managed
trait DummyEnv extends ShortenerSpec {
  override protected def config: TestConfig = super.config.copy(activation = super.config.activation ++ Activation(Repo -> Repo.Dummy))
}
trait ProdEnv extends ShortenerSpec {
  override protected def config: TestConfig = super.config.copy(activation = super.config.activation ++ Activation(Repo -> Repo.Prod))
}

/** The contract of the integration point, written once. Tests share state and run in parallel: own data only. */
abstract class LinksContract extends ShortenerSpec {
  "Links" should {
    "return a link that was put" in {
      (links: Links[IO], entropy: Entropy2[IO]) =>
        for {
          slug <- entropy.nextLong(Long.MaxValue).map(Slug.fromNumber)
          _    <- links.put(slug, Url("https://example.org/a"))
          got  <- links.get(slug)
          _    <- assertIO(got.contains(Url("https://example.org/a")))
        } yield ()
    }
    "refuse a taken slug and keep the first url" in {
      (links: Links[IO], entropy: Entropy2[IO]) =>
        for {
          slug   <- entropy.nextLong(Long.MaxValue).map(Slug.fromNumber)
          _      <- links.put(slug, Url("https://example.org/first"))
          second <- links.put(slug, Url("https://example.org/second")).attempt
          got    <- links.get(slug)
          _      <- assertIO(second == Left(SlugTaken(slug)) && got.contains(Url("https://example.org/first")))
        } yield ()
    }
  }
}
final class LinksContractDummy extends LinksContract with DummyEnv
final class LinksContractFiles extends LinksContract with ProdEnv

/** Business logic through its interface. The same bodies run on dummies and on the real implementations. */
abstract class ShortenerTest extends ShortenerSpec {
  "Shortener" should {
    "resolve what it shortened" in {
      (shortener: Shortener[IO]) =>
        for {
          slug <- shortener.shorten("HTTPS://b%C3%BCcher.example/page")
          url  <- shortener.resolve(slug)
          _    <- assertIO(url == Url("HTTPS://b%C3%BCcher.example/page"))
        } yield ()
    }
    "refuse what is not an http(s) url" in {
      (shortener: Shortener[IO]) =>
        for {
          ftp    <- shortener.shorten("ftp://example.org/file").attempt
          noHost <- shortener.shorten("http:no-host").attempt
          _      <- assertIO(ftp == Left(ShortenError.InvalidUrl("ftp://example.org/file")) && noHost == Left(ShortenError.InvalidUrl("http:no-host")))
        } yield ()
    }
  }
}
final class ShortenerTestDummy extends ShortenerTest with DummyEnv
final class ShortenerTestFiles extends ShortenerTest with ProdEnv

/** Fails the compilation when a role cannot be wired: a missing binding, a conflict, an axis choice that nothing covers. */
final class WiringTest extends SpecWiring(Launcher)
```

What the skeleton shows, by rule of section 2: the trait and its two
implementations in one file of the main sources (1, 2, 6); `zio.IO` only in
`Launcher`, in the `include` lines and in the tests (3); a collision is a
value that the logic handles, a failing disk is a defect (4); no
constructor call in the wiring (5); both `Links` always bound, chosen by
`-u repo:dummy` or by the test's activation (6); two roles, no `main` (7);
the same test bodies on both implementations (9).

Run it: `sbt -batch test`;
`sbt -batch "runMain shortener.Launcher -u repo:dummy :shortener"`;
`... -u repo:dummy :import -- https://example.org`; `... :help`. A packaged
application gets a script around the same main class; "the launcher" below
means either.

## 4. BIO: code against `F[+_, +_]`

Declare the parameter as `F[+_, +_]` in every trait, class and module of
the application's own; an adapter of a cats-effect library may take `F[_]`.

| The code needs | Constraint | It gives |
|---|---|---|
| `map`, `as`, `void` | `Functor2` | |
| pure values, sequencing without dependence | `Applicative2` | `F.pure`, `F.unit`, `*>`, `F.traverse`, `F.when`, `F.unless` |
| `flatMap`, for-comprehensions | `Monad2` | `tap`, `F.foldLeft` |
| to fail with a typed error | `ApplicativeError2` | `F.fail`, `F.fromEither`, `F.fromOption(err)(opt)`, `leftMap` |
| to recover | `Error2` | `catchAll`, `catchSome`, `attempt`, `redeem`, `tapError`, `.fromOption(err)` on `F[E, Option[A]]` |
| acquire and release | `Bracket2` | `F.bracket`, `guarantee` |
| defects | `Panic2` | `F.terminate`, `orTerminate`, `sandbox` |
| synchronous side effects | `IO2` | `F.sync`, `F.syncThrowable` |
| callbacks, `Future`s | `Async2` | `F.async`, `F.fromFuture` |
| time | `Temporal2` | `F.sleep`, `.timeout(d)`, `.timeoutFail(err)(d)` |
| parallelism, racing | `Parallel2`, `Concurrent2` | `F.parTraverse`, `zipPar`, `race` |
| fibers | `Fork2` | `fork` |
| `Ref`, `Promise`, `Semaphore` | `Primitives2` | `F.mkRef`, `F.mkPromise`, `F.mkSemaphore` (with `Functor2` or more also in scope; alone, `Primitives2[F].mkRef`) |

In the chain `Functor2 < Applicative2 < Monad2 < Error2 < Bracket2 < Panic2
< IO2 < Async2` each includes those before it (`ApplicativeError2` sits
between `Applicative2` and `Error2`; `Async2` also gives `Concurrent2` and
`Parallel2`). `Temporal2`, `Fork2` and `Primitives2` are separate: name them.
Capabilities taken as constructor parameters: `Clock2[F]`, `Entropy2[F]`,
`BlockingIO2[F]` (`syncBlocking`), `Scheduler2[F]` (retry policies),
`UnsafeRun2[F]` (to run `F` from a callback at an edge), `LogIO2[F]`.

- **Ask for the weakest constraint that compiles.** Business logic is
  usually `Error2`. Starting with `IO2` and weakening later is fine;
  shipping logic that needs `IO2` is a sign that it does I/O itself.
- **Syntax comes with the name.** `import izumi.functional.bio.{F, Error2}`
  brings the methods of `Error2` and below; `F.` summons the strongest
  instance in scope. No wildcard imports. In a test, where `F` is
  `zio.IO`, the same import gives the same methods (`.attempt`); without
  it only ZIO's own exist.
- **Context bounds are constructor parameters.** distage fills them from
  the graph, where the launcher and the testkit put the instances of the
  chosen runtime. For ZIO that is every row above, the capabilities, and,
  with `zio-interop-cats` on the classpath, cats-effect's `Async`.
- **State**: `F.mkRef` inside a `Lifecycle.LiftF` (needs `Applicative2` or
  stronger), bound with `.fromResource[...]`, as `Links.Dummy`. On the
  ref: `get`, `modify(f)`, `update_(f)` (`update` returns the new value).
- **Errors**: one closed error type per component; the method's `E` is the
  narrowest that is true. A consumer handles a dependency's error or maps
  it into its own type. Do not encode what nobody can handle (out of
  memory, a dead database): let it be a defect, logged at the edge.
  `Throwable` in `E` belongs to edges (`F[Throwable, _]` of a role, of a
  library adapter), not to interfaces of the domain.
- **cats-effect libraries** (http4s, doobie, fs2): inside a BIO class
  `import izumi.functional.bio.catz.*` derives the cats instances for
  `F[Throwable, _]` from the BIO ones in scope: `Monad`, `MonadError`,
  `MonadCancel` (from `Panic2`), `Sync` (from `IO2: BlockingIO2: Clock2`),
  `Concurrent` (from `IO2: Concurrent2: Fork2: Primitives2`, so
  `Async2: Fork2: Primitives2` is enough; this serves http4s routes),
  `Async` (from `Async2: Temporal2: Fork2: Primitives2: BlockingIO2:
  Clock2`). Where that list is too long (a server, a client, a pool), take
  `Async[F[Throwable, _]]` as an implicit constructor parameter instead:
  the graph has it. A cats `Resource` becomes a component through
  `Lifecycle.fromCats` or `Lifecycle.OfCats`. Keep the `catz.*` import
  inside the class that needs it: where a cats instance for the same type
  is also in scope, the two can be ambiguous.
- **Why ZIO at the edges**: it is the effect runtime that BIO ships
  instances for. The components do not know which runtime runs them.

## 5. distage: the wiring

```scala
make[X[F]].from[X.Impl[F]]            // the default: constructor and context bounds from the graph
make[X[F]].fromResource[X.Dummy[F]]   // a class that extends Lifecycle: acquired, later released
make[A].fromValue(a); make[A].fromEffect(fa); make[A].from((b: B) => f(b))
make[X].named("id")                   // consumer: `x: X @Id("id")`
many[Api[F]].add[A1[F]].weak[A2[F]]   // consumer: `Set[Api[F]]`; a weak element only if something else needs it
modify[X](f)                          // change what another module bound
make[X].tagged(Repo.Prod); tag(Repo.Prod) // one binding; every binding of the module (an included module keeps its own choice on that axis)
makeConfig[Cfg]("path")               // in a ConfigModuleDef: a case class from HOCON
makeRole[R[F]]                        // in a RoleModuleDef
makeTrait[T]; makeFactory[Factory]    // abstract members filled from the graph; a factory of non-singletons
makeSubcontext[H](submodule).localDependency[RequestId] // consumer: `Subcontext[H]`, a graph per request
```

- **Never restate a constructor.**
  `make[X].from { (a: A, b: B, c: Cfg) => new Impl(a, b, c.limit) }` drifts
  with every new parameter. Write `make[X].from[Impl]`, and give a derived
  value a type of its own that the constructor takes: a sub-config
  (`makeConfig[LimitsCfg]("x.limits")`) or a small wrapper bound with a
  one-argument function.
- **Modules are `def name[F[+_, +_]: TagKK]: ModuleDef`**; `TagKK` keeps the
  type parameter known at run time. A plugin (`PluginDef`) includes them at
  the chosen `F`.
- **Everything is a singleton of its graph, and only what the roots need
  is built.** Roots are the roles named at launch, or the arguments of a
  test. A binding that no root needs is never provisioned, so always bind
  both implementations. Do not construct components in the module itself:
  `fromValue(new X(...))` runs when the module is defined. `fromValue` is
  for values that already exist and for cheap constants.
- **Cleanup is a `Lifecycle`**: `Lifecycle.make(acquire)(release)`,
  `Lifecycle.fromCats(resource)`, or a class extending `Lifecycle.Make`,
  `Lifecycle.LiftF` (no release), `Lifecycle.Of`, `Lifecycle.OfCats`. Prefer
  the class with `.fromResource[C[F]]`: its implicits then come from the
  graph and not from the place where the module is written.
- **Axes.** `StandardAxis`: `Repo` (`Prod`/`Dummy`: stores), `World`
  (`Real`/`Mock`: third parties), `Scene` (`Managed`/`Provided`: who
  provisions what the real implementations need), `Mode` (`Prod`/`Test`).
  An own axis is `object Transport extends Axis { case object Http extends
  AxisChoiceDef; case object InProcess extends AxisChoiceDef }`, on the
  command line `transport:inprocess`. For a `make`: a binding contradicted
  by the activation is dropped, and if one is left it is used. If several
  are left, one of them wins only when all its axes are set and its tags
  include the tags of every other one and more; so an untagged binding
  serves as a default only when every tagged alternative is contradicted.
  Anything else is an error: an axis is unset, or the key is bound twice.
  The simple way to stay inside this rule: tag both alternatives with the
  choices of one axis, and give every axis a default. Never branch on a
  flag inside a binding and never keep a plugin per environment.
- **Config** is read from resources named `<name>.conf`,
  `<name>-reference.conf` and `<name>-reference-dev.conf`, where `<name>`
  is each launched role, then `application`, then `common`; the earlier
  overrides the later, so a role's files outrank the shared ones. `-c file`
  before the first `:role` overrides the shared files only; `-c file` after
  a `:role` overrides that role's. The launcher logs the files it used,
  highest priority first: read that list when a value is not the expected
  one. Tests read `test` (`TestConfig.configBaseName`) in place of a role
  name. Do not call `ConfigFactory` yourself.
- **Looking at a graph**: `--debug-dump-graph` on the launcher writes
  GraphViz files into `target/`; most planning errors name the bindings
  involved by file and line.

## 6. Roles and the launcher

- `RoleService[F[Throwable, _]]`: `start` returns a
  `Lifecycle[F[Throwable, _], Unit]`. Its acquire must finish; what runs
  for the life of the service is a resource in the graph (a server) or a
  fiber: `Lifecycle.fork_((work *> F.sleep(10.seconds)).forever)`, with
  `Monad2: Fork2: Temporal2`. What else `start` has to do goes into the
  forked effect (`fork_(log.info("started") *> loop)`), not into a
  `flatMap` of lifecycles, which needs more evidence than a role has. The
  launcher then waits for a signal and releases everything in order.
  `RoleTask[F[Throwable, _]]`: `start` returns `F[Throwable, Unit]`. Tasks
  run first; a launch of tasks only ends after the last one.
- A role needs a companion `object X extends RoleDescriptor` with its `id`.
- `launcher [options] :role [role options] -- [free arguments] :role ...`
  with `-u axis:choice` (repeatable), `-c file.conf`, `-ll debug`,
  `-lf json`, `--debug-dump-graph`. `BundledRolesModule` adds `:help`,
  `:configwriter`, `:all-roles`, `:all-tasks`.
- **Which choices a launch has**: `Activation @Id("default")`, which is
  `mode:prod repo:prod world:real scene:provided`, then
  `Activation @Id("additional")`, then the `activation { axis = choice }`
  section of the config, then `-u`; the later wins. Defaults of the
  application's own axes go into `"additional"`:

```scala
// src/main/scala/shortener/Launcher.scala
package shortener

import distage.plugins.PluginConfig
import distage.{Activation, Module, ModuleDef}
import izumi.distage.roles.RoleAppMain

object Launcher extends RoleAppMain.LauncherBIO[zio.IO] {
  override protected def pluginConfig: PluginConfig = PluginConfig.const(List(ShortenerPlugin, PostgresDockerPlugin))

  override protected def roleAppBootOverrides(argv: RoleAppMain.ArgV): Module =
    super.roleAppBootOverrides(argv) ++ new ModuleDef { // without `super` the application loses LogIO2[F]
      make[Activation].named("additional").fromValue(Activation(Transport -> Transport.Http))
    }
}
```

- `PluginConfig.const(List(...))` names the plugins and works everywhere;
  `PluginConfig.cached(pluginsPackage = "x.plugins")` scans the classpath
  at run time (JVM only; not reliable under Graal native image).
- **Several services are several roles of one launcher**, not several
  programs. What one role needs from another is an interface with a
  binding per transport, so that they run in one process or apart:

```scala
make[AnalyticsClient[F]].tagged(Transport.InProcess).from[AnalyticsClient.InProcess[F]] // takes Analytics[F], calls it
make[AnalyticsClient[F]].tagged(Transport.Http).from[AnalyticsClient.Http[F]]           // takes an http4s Client
```

  `Launcher -u repo:dummy -u transport:inprocess :all-roles` is then the
  whole product in one JVM with nothing external: the product simulation of
  `dual-tests-driven-design`. Keep it working.

## 7. distage-testkit

- `Spec2[F] with AssertIO2[F]` for a bifunctor (`assertIO(cond)`); `Spec1[F]`
  for `F[_]`; `SpecZIO` when tests should use the ZIO environment;
  `SpecIdentity` without effects. Suites are ScalaTest word specs:
  `"X" should { "do y" in { (dep: Dep[F]) => ... } }`. The arguments of the
  function are the roots of that test's graph; an effectful body returns
  `F[_, Unit]` or `F[_, Assertion]`. An ordinary error that escapes fails
  the test (one that is not a `Throwable` as "unexpectedly got bad
  branch"); ScalaTest's `cancel(...)` cancels it. Assert on `.attempt`.
- **`TestConfig`**, changed with `super.config.copy(...)`: `pluginConfig`
  (the launcher's plugins, not a graph made for tests); `activation`
  (default `mode:test repo:prod world:real scene:managed`);
  `moduleOverrides` (small: a fixed clock, a config value; add with
  `super.config.moduleOverrides ++ new ModuleDef {...}`, replace what a
  base suite already overrides with `... overriddenBy new ModuleDef {...}`,
  and never assign a fresh module: `Spec2` keeps `LogIO2[F]` there);
  `memoizationRoots`; `forcedRoots`;
  `parallelEnvs`/`parallelSuites`/`parallelTests`; `configBaseName`.
- **Environments.** A memoization root and all it depends on (a pool, a
  container, the DDL) is built once and shared by the suites of one
  environment, when a test reaches it: listing a key there does not make
  it a root. Suites share an environment only while their configs are
  alike: a difference in almost any field (plugins, activation, overrides,
  bootstrap, log level, planning options) can split them. Derive every
  suite from one base class and change its config only through
  `super.config.copy`; the `Dummy` and `Prod` traits differ by activation,
  so each has instances of its own. `debugOutput = true` prints the
  environments.
- **Tests run in parallel on shared state.** Each test creates its own
  data under random identifiers and asserts nothing about the whole store.
- **An integration check that returns a failure cancels the test, it does
  not fail it**, and a run with nothing else wrong still exits with 0
  ("canceled 8" in the summary, each with its reason). That is right on a
  laptop without docker and wrong in CI: check the count there. A check
  that throws is an error, not a cancellation.
- `forcedRoots` adds what no test argument reaches: a weak set element (an
  API to mount on a test server), a migration (also among the memoization
  roots, to run once).
- **The wiring check**: `final class WiringTest extends SpecWiring(Launcher)`
  in the test sources checks the wiring of every role while compiling,
  and again when run: missing bindings, conflicts, an axis choice that
  nothing covers. It has to be compiled apart from the plugins it checks
  (test scope or another module). It does not prove every joint
  combination of choices: bindings tagged with two axes at once can leave
  a combination without a binding, so launch the combinations you support.
- Not in this stack: munit, zio-test or bare ScalaTest for components; a
  mocking library; a module graph written for tests; `Thread.sleep`.

## 8. Databases and containers

The real implementation of a store follows `Links.Files`: a class over an
adapter, an integration check, the scene axis for where the system comes
from. With doobie and Postgres the parts that are not obvious are:

```scala
// src/main/scala/shortener/postgres.scala
package shortener

import cats.effect.{Async, Sync}
import distage.StandardAxis.Scene
import distage.{Id, Lifecycle}
import doobie.free.connection.ConnectionIO
import doobie.hikari.HikariTransactor
import doobie.util.transactor.Transactor
import izumi.distage.docker.Docker.DockerPort
import izumi.distage.docker.bundled.PostgresDocker
import izumi.distage.docker.modules.DockerSupportModule
import izumi.distage.model.provisioning.IntegrationCheck
import izumi.distage.plugins.PluginDef
import izumi.functional.bio.Panic2
import izumi.fundamentals.platform.integration.{PortCheck, ResourceCheck}

import scala.concurrent.ExecutionContext

final case class PostgresCfg(jdbcDriver: String, url: String, user: String, password: String)
final case class PostgresPortCfg(host: String, port: Int)

/** The one place where doobie meets F. A failing database is a defect here, not a domain outcome. */
final class SQL[F[+_, +_]: Panic2](transactor: Transactor[F[Throwable, _]]) {
  import izumi.functional.bio.catz.*
  def execute[A](conn: ConnectionIO[A]): F[Nothing, A] = transactor.trans.apply(conn).orTerminate
}

/** The pool: a cats-effect Resource as a Lifecycle, with the check that decides between start and refusal. */
final class TransactorResource[F[_]: Async](cfg: PostgresCfg, at: PostgresPortCfg, portCheck: PortCheck, blockingEC: ExecutionContext @Id("io"))
  extends Lifecycle.OfCats(
    HikariTransactor.newHikariTransactor(cfg.jdbcDriver, cfg.url.replace("{host}", at.host).replace("{port}", at.port.toString), cfg.user, cfg.password, blockingEC)
  )
  with IntegrationCheck[F] {
  override def resourcesAvailable(): F[ResourceCheck] =
    Sync[F].delay(portCheck.checkPort(at.host, at.port, s"Couldn't connect to postgres at ${at.host}:${at.port}"))
}

/** Scene.Managed: distage starts or reuses a container, and the address comes from it. */
object PostgresDockerPlugin extends PluginDef {
  tag(Scene.Managed)
  include(DockerSupportModule[zio.Task])
  make[PostgresDocker.Container].fromResource(PostgresDocker.make[zio.Task])
  make[PostgresPortCfg].from {
    (docker: PostgresDocker.Container) =>
      val address = docker.availablePorts.first(DockerPort.TCP(5432))
      PostgresPortCfg(address.hostString, address.port)
  }
}
```

In the module tagged `Repo.Prod`: `make[SQL[F]]`,
`make[Transactor[F[Throwable, _]]].fromResource[TransactorResource[F[Throwable, _]]]`
and `make[PortCheck].from(new PortCheck(3.seconds))`. Among the configs (a
`ConfigModuleDef`): `makeConfig[PostgresCfg]("postgres")`, and in one
tagged `Scene.Provided`: `makeConfig[PostgresPortCfg]("postgres")`, with
`url = "jdbc:postgresql://{host}:{port}/postgres"` in the config file.
Dependencies: doobie and `distage-framework-docker`;
`izumi.distage.docker.bundled` has Postgres, Kafka, Cassandra, DynamoDB,
ElasticMQ and Zookeeper. By default a matching container is reused and
stays up after the run. `docker ps -a -f 'label=distage.type'` lists what
distage started on this docker daemon, for any project: remove by id the
ones that are yours. Put a component that depends on the container among
the memoization roots.

## 9. logstage

- `log.info(s"Shortened $url to $slug")`: an ordinary `s"..."` inside the
  call. The macro keeps names and values apart (`url=... slug=...` in
  text, fields in JSON). `${expr -> "name"}` names an expression;
  `${expr -> "name" -> null}` prints its value without the name. Levels:
  `trace`, `debug`, `info`, `warn`, `error`, `crit`, and `audit`.
- `LogIO2[F]` is injected: the launcher and `Spec2` bind it. Do not build
  an `IzLogger` in a component and do not use SLF4J in your own code;
  `logstage-adapter-slf4j` routes the libraries' logs.
- `log.withCustomContext("requestId" -> id)` gives a logger that adds the
  field to every message.
- In the config, a level with the packages it applies to:
  `logger { levels = { debug = ["shortener.repo"] }, json = false }`. On
  the launcher `-ll debug` sets the root level and `-lf json` the format.

## 10. Symptoms

| What you see | Cause and fix |
|---|---|
| `ambiguous implicit values: both method BIOToAsync ... and value evidence$N of type cats.effect.Async[F]` | `catz.*` is imported where a cats-effect instance for the same type is in scope and both apply. Import it inside the BIO class only, not at the top of a file that also has classes over cats' `F[_]`. |
| `could not find implicit value ... QuasiApplicative` at `Lifecycle.LiftF` | The class asks for less than `Applicative2`. |
| `value attempt is not a member of zio.IO[...]` in a test | Import the typeclass: `import izumi.functional.bio.Error2`. |
| `Conflicting definitions available without a disambiguating axis choice` | Two bindings of one key are both valid; the message names them. They differ on an axis that is unset (give it a default in `Activation @Id("additional")`, or a choice in the test's `activation`), or the key is bound twice (in a test: `++` where `overriddenBy` was meant). |
| `Instance is not available in the object graph: {type.X[...]}`, at start, in a test, or as a compilation error of the `SpecWiring` class ("Found a problem with your DI wiring") | No binding of `X` under this activation, or it is bound at another `F`, or its module is not included. For `logstage.LogIO`: `roleAppBootOverrides` without `super...++`, or a test's `moduleOverrides` replaced instead of appended. |
| Tests `!!! CANCELED !!!` | Usually an integration check that returned a failure: docker or the service is unreachable. The reason is printed with it. |
| A route answers 404 in a test; an API is missing from a `Set` | A weak set element without a root: add its key to `forcedRoots`. |
| A container or a pool per suite; slow tests | The suites' configs differ, or the component is not among the memoization roots. One base class, no overrides of memoized parts. |
| `Test failed, unexpectedly got bad branch. Typed error of class=...` | A typed error that is not a `Throwable` left the test body. |
| `Could not find implicit for izumi.distage.plugins.ForcedRecompilationToken[T]` at `extends PluginDef` | Scala 3.10 with izumi 1.2.25. Use Scala 3.9.0 or 3.3.7. |
| `Failed to load resource:X.conf (available: X.conf)` at start | A file in the working directory has the name of a default config resource (`<role>.conf`, `common.conf`, `application.conf`) that is not on the classpath. Name a `-c` file otherwise: `local.conf`. |
| `Undefined macro parameter product-name` (info) | The `-Xmacro-settings` of the skeleton's `build.sbt`. The `git-*` ones come from sbt-git and can be ignored. |
| `F[Throwable, _] takes no type parameters, expected: 1` (Scala 2); `Type argument F[Throwable, ?] does not have the same kind as its bound` (Scala 3) | The kind-projector options of the skeleton's `build.sbt` are missing. |

## 11. Where to look

- https://github.com/7mind/distage-example, directory `bifunctor-tagless`:
  the reference application.
- https://izumi.7mind.io/ : `distage/`, `bio/`, `logstage/`, and
  `guidelines.html`, the workflow this skill follows.
- The tag `v<version>` of https://github.com/7mind/izumi when a signature
  is in doubt. Check a signature before guessing it.

## 12. distage in other languages

The model of section 5 (modules, a plan made before anything is built,
activation axes, lifecycles) exists as ports for other languages. When to
take one, and when only to propose it, is in `dual-tests-driven-design`.

| Language | Port | Install | Has |
|---|---|---|---|
| Go | [gore](https://github.com/7mind/gore) | `go get github.com/7mind/gore` | roles, verification; Go 1.26+; unreleased |
| C#, Unity | [DICS](https://github.com/PlayQ/dics) | NuGet `DICS`; Unity `com.playq.dics` | axes, lifecycles; no role launcher documented |
| C++26 | [dicxx](https://github.com/7mind/dicxx) | header-only | roles, verification in the compiler; GCC 16 or Clang 23 |
| Python | [chibi-izumi](https://github.com/7mind/izumi-chibi-py) | `pip install chibi-izumi` | roles, verification; Python 3.12+ |
| TypeScript | [izumi-chibi-ts](https://github.com/7mind/izumi-chibi-ts) | `npm install @izumi-framework/izumi-chibi-ts` | roles, verification; Node 22+, ESM |

"Roles" is a launcher with `-u axis:choice :role`; "verification" checks
that every activation gives a plan. The ports are young: none documents a
testkit, config binding or integration checks. Read the README of the one
in use.
