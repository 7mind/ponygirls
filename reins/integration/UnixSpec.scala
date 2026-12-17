package reins

import distage.StandardAxis.Repo
import distage.plugins.PluginConfig
import distage.{Activation, Lifecycle, ModuleDef}
import izumi.distage.testkit.model.TestConfig
import zio.{Task, ZIO}

import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit
import scala.concurrent.duration.*

final class TailnetsUnix extends TailnetsContract {
  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.const(List(NetworkPlugin)),
    activation = super.config.activation ++ Activation(Repo -> Repo.Prod),
    moduleOverrides = super.config.moduleOverrides ++ new ModuleDef {
      make[GatewayConfig].fromResource[GatewayFixture]
    },
  )
}

/** A private daemon with the real control socket and no Tailscale access. */
final class GatewayFixture extends Lifecycle.Of[Task, GatewayConfig](GatewayFixture.resource)
object GatewayFixture {
  def resource: Lifecycle[Task, GatewayConfig] = for {
    root <- Lifecycle.make[Task, Path](ZIO.attemptBlocking(Files.createTempDirectory("reins-test"))) { root =>
      ZIO.attemptBlocking {
        Files.deleteIfExists(root.resolve("ctl"))
        Files.deleteIfExists(root.resolve("nodes"))
        Files.delete(root)
      }
    }
    socket = root.resolve("ctl")
    daemon <- Lifecycle.make[Task, Process](ZIO.attemptBlocking {
      val command = new ProcessBuilder(Path.of("target/reins-tsnet").toAbsolutePath.toString, "--dummy", "--socket", socket.toString,
        "--state-dir", root.resolve("nodes").toString, "--target", "http://127.0.0.1:1", "--origin", "https://example.test")
      command.environment().clear()
      command.inheritIO().start()
    }) { daemon => ZIO.attemptBlocking {
      daemon.destroy()
      if (!daemon.waitFor(5, TimeUnit.SECONDS)) daemon.destroyForcibly().waitFor()
      ()
    }}
    _ <- Lifecycle.liftF[Task, Unit](ZIO.attemptBlocking {
      val until = 5.seconds.fromNow
      while (!Files.exists(socket) && daemon.isAlive && until.hasTimeLeft()) daemon.waitFor(10, TimeUnit.MILLISECONDS)
      require(daemon.isAlive && Files.exists(socket), "test gateway failed to start")
    })
  } yield GatewayConfig(socket.toString)
}
