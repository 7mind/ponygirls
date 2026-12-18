package ponygirls.retrieval

import cats.effect.{IO, Ref, Resource}
import cats.effect.std.Queue
import cats.syntax.all.*
import com.comcast.ip4s.{Host, Port}
import distage.{Activation, ModuleDef}
import distage.StandardAxis.World
import izumi.distage.testkit.model.TestConfig
import java.nio.file.Files
import java.time.Instant
import org.http4s.{HttpApp, Method, Response, Status}
import org.http4s.client.Client
import org.http4s.ember.server.EmberServerBuilder
import ponygirls.runtime.{CatsIOInjector, CheckedIO}
import ponygirls.testkit.{BackendSpec, CatsFixture}
import scala.concurrent.duration.*

private final case class ReportScene(identity: ReportedIdentity[CheckedIO], publication: Ref[IO, Option[EmbeddingManifest]],
  events: Ref[IO, List[ManifestEvent]], outageCode: String)

abstract class ReportedIdentityContract(world: World.AxisChoiceDef) extends BackendSpec {
  private type Publication = Ref[IO, Option[EmbeddingManifest]]
  private final case class Inputs(transport: EmbeddingTransport, module: ModuleDef, outageCode: String)
  private val bound = EmbeddingManifest(EmbeddingSpace("fixture", "first", 3, false, "find:", "keep:", "cosine"),
    Some(ManifestDetails("Controlled", "a" * 64, "runtime", "float32", "mean", 512, 3, Nil)))
  private val other = bound.copy(space = bound.space.copy(revision = "second"))
  private def transport(base: String, credential: String): EmbeddingTransport =
    EmbeddingTransport(s"$base/embeddings", credential, 5.seconds, 4096, 8, 1024, 16384)

  private def memory(publication: Publication): Resource[IO, Inputs] = Resource.pure {
    val inputs = new ModuleDef { make[Publication].fromValue(publication) }
    Inputs(transport("http://127.0.0.1:1", "unused"), inputs, "model-transport")
  }
  private def loopback(publication: Publication): Resource[IO, Inputs] = for {
    file <- Resource.make(IO.blocking(Files.createTempFile("reported-identity-", ".empty")))(path => IO.blocking(Files.delete(path)))
    app = HttpApp[IO] { request =>
      if (request.method != Method.GET || request.uri.path.renderString != "/manifest") IO.pure(Response[IO](Status.NotFound))
      else publication.get.map {
        case None => Response[IO](Status.ServiceUnavailable)
        case Some(manifest) => Response[IO](Status.Ok).withEntity(manifest.json.noSpaces)
      }
    }
    server <- EmberServerBuilder.default[IO].withHost(Host.fromString("127.0.0.1").get).withPort(Port.fromInt(0).get).withHttpApp(app).build
    base = s"http://127.0.0.1:${server.address.getPort}"
    endpoint = transport(base, file.toString)
    http <- JsonHttp.client(endpoint.deadline)
    inputs = new ModuleDef {
      make[Client[IO]].fromValue(http)
      make[HttpEmbeddingService.Watch].fromValue(HttpEmbeddingService.Watch(s"$base/manifest", HttpEmbeddingService.WatchInterval, endpoint.deadline))
    }
  } yield Inputs(endpoint, inputs, "model-http")

  private def scene(selected: Activation, setup: Publication => Resource[IO, Inputs]): Resource[IO, ReportScene] = for {
    publication <- Resource.eval(Ref.of[IO, Option[EmbeddingManifest]](Some(bound)))
    events <- Resource.eval(Ref.of[IO, List[ManifestEvent]](Nil))
    ticks <- Resource.eval(Ref.of[IO, Long](0L))
    inputs <- setup(publication)
    module = HttpEmbeddingService.reporting(inputs.transport, event => events.update(_ :+ event), ticks.getAndUpdate(_ + 1).map(Instant.ofEpochSecond))
    identity <- CatsIOInjector().produceGet[ReportedIdentity[CheckedIO]](module ++ inputs.module, selected).toCats[IO]
  } yield ReportScene(identity, publication, events, inputs.outageCode)

  override protected def config: TestConfig = {
    val base = super.config
    val selected = base.activation ++ Activation(World -> world)
    base.copy(activation = selected, moduleOverrides = base.moduleOverrides ++ new ModuleDef {
      make[Resource[IO, ReportScene]].tagged(World.Mock).from(() => scene(selected, memory))
      make[Resource[IO, ReportScene]].tagged(World.Real).from(() => scene(selected, loopback))
    })
  }

  private def check(name: String)(exercise: ReportScene => IO[Unit]): Unit = name in {
    (resource: Resource[IO, ReportScene], fixture: CatsFixture) => fixture.run(resource.use(exercise).timeout(30.seconds))
  }
  private def refused[A](action: CheckedIO[RetrievalError, A]): IO[Unit] =
    action.map(result => assertEquals(result.left.map(_.code), Left("model-identity")))

  check("a declared manifest without report details is not a reported identity") { scene =>
    scene.publication.set(Some(bound.copy(details = None))) *> refused(scene.identity.current)
  }

  // Only bad stamps drive this watch. Reaching the next wait proves even a silent observation has finished.
  check("a changed manifest holds through a failed question until the bound identity is reported again") { scene =>
    val identity = scene.identity
    for {
      initial <- identity.current.rethrow
      verified <- identity.initial(initial, verified = true).rethrow
      state <- Ref.of[IO, IdentityState](verified)
      signals <- Queue.unbounded[IO, Unit]
      waiting <- Queue.unbounded[IO, Unit]
      binding = new ReportedIdentity.Binding[CheckedIO] {
        def manifest: EmbeddingManifest = initial
        def read: CheckedIO[Nothing, IdentityState] = state.get.map(Right(_))
        def modify(change: IdentityState => (IdentityState, Option[ManifestEvent])): CheckedIO[Nothing, Option[ManifestEvent]] = state.modify(change).map(Right(_))
        def wake: CheckedIO[Nothing, Unit] = signals.offer(()).as(Right(()))
        def await: CheckedIO[Nothing, Unit] = (waiting.offer(()) *> signals.take).as(Right(()))
      }
      _ <- identity.watch(binding).rethrow.background.use { _ => for {
        _ <- waiting.take
        _ <- identity.before(binding).rethrow
        _ <- scene.publication.set(Some(other))
        _ <- refused(identity.answer(binding, List(other.id))) *> waiting.take
        changed <- state.get
        _ <- refused(identity.before(binding))
        _ <- scene.publication.set(None)
        outage <- identity.current
        _ <- refused(identity.answer(binding, Nil)) *> waiting.take
        _ <- state.get.map(held => assertEquals(held, changed))
        _ <- refused(identity.before(binding))
        _ <- scene.publication.set(Some(bound))
        _ <- refused(identity.answer(binding, List(bound.id, bound.id))) *> waiting.take
        restored <- state.get
        _ <- identity.before(binding).rethrow *> identity.answer(binding, List(bound.id)).rethrow
        events <- scene.events.get
        _ <- IO {
          assertEquals(initial, bound)
          assertEquals(verified, IdentityState.Verified(Instant.EPOCH))
          assertEquals(changed, IdentityState.Changed(other, Instant.ofEpochSecond(1)))
          assertEquals(outage.left.map(_.code), Left(scene.outageCode))
          assertEquals(restored, IdentityState.Verified(Instant.ofEpochSecond(3)))
          assertEquals(events, List(ManifestEvent.Changed(bound.id, other), ManifestEvent.Restored(bound.id)))
        }
      } yield () }
    } yield ()
  }
}

final class MemoryReportedIdentityTest extends ReportedIdentityContract(World.Mock)
final class HttpReportedIdentityTest extends ReportedIdentityContract(World.Real)
