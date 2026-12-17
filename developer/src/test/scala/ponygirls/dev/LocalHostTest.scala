package ponygirls.dev

import cats.effect.IO
import distage.plugins.PluginConfig
import io.github.classgraph.ClassInfo
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.{AssertIO2, Spec2}
import java.nio.file.{Files, Path}
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.ConcurrentLinkedQueue
import ponygirls.auth.Secrets
import scala.jdk.CollectionConverters.*
import zio.ZIO

final class LocalHostTest extends Spec2[zio.IO] with AssertIO2[zio.IO] {
  override def _sbtIsClassDefinedInCurrentTestModule(loader: ClassLoader): ClassInfo => Boolean =
    info => info.getName == getClass.getName
  override protected def config: TestConfig = super.config.copy(pluginConfig = PluginConfig.const(List(DeveloperPlugin)))

  "The process hosting the developer roles" should {
    "wait for readiness, isolate credentials, then drain each listener before removing its directory" in {
      (host: LocalHost[zio.IO], ports: Ports) =>
        val released = new ConcurrentLinkedQueue[Path]
        val listener = new LocalServer {
          def serve(settings: LocalSettings, ready: IO[Unit]): IO[Unit] =
            (IO.blocking(Files.writeString(settings.home.resolve("bound"), settings.origin)) *> ready *> IO.never[Unit])
              .onCancel(IO.blocking {
                if (Files.exists(settings.home.resolve("bound"))) released.add(settings.home)
                ()
              })
        }
        def valid(bound: Listening): Boolean = {
          val file = bound.credential
          val directory = file.getParent
          Files.getPosixFilePermissions(directory) == PosixFilePermissions.fromString("rwx------") &&
            Files.getPosixFilePermissions(file) == PosixFilePermissions.fromString("rw-------") &&
            Secrets.canonical(Files.readString(file).stripTrailing()) && Files.readString(directory.resolve("bound")) == bound.origin
        }
        for {
          dirs <- host.start("first", ports.haystack, listener).use { first =>
            host.start("second", ports.chronicle, listener).use { second => ZIO.attemptBlocking {
              assert(valid(first) && valid(second))
              assert(first.origin != second.origin && Files.mismatch(first.credential, second.credential) != -1L)
              List(second.credential.getParent, first.credential.getParent)
            }}
          }
          _ <- assertIO(released.asScala.toList == dirs && dirs.forall(dir => Files.notExists(dir)))
        } yield ()
    }
  }
}
