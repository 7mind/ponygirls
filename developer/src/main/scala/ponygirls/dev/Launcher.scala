package ponygirls.dev

import distage.{Id, Lifecycle, TagKK}
import distage.config.ConfigModuleDef
import distage.plugins.PluginConfig
import izumi.distage.plugins.PluginDef
import izumi.distage.roles.RoleAppMain
import izumi.distage.roles.launcher.{AppShutdownInitiator, AppShutdownStrategy}
import izumi.distage.roles.model.{RoleDescriptor, RoleService}
import izumi.distage.roles.model.definition.RoleModuleDef
import izumi.functional.bio.IO2
import izumi.fundamentals.platform.cli.model.EntrypointArgs
import logstage.{IzLogger, LogIO2}
import scala.concurrent.Promise
import zio.{Task, ZIO}

final case class Ports(haystack: Int, manure: Int, chronicle: Int, blabber: Int) {
  private val values = List(haystack, manure, chronicle, blabber)
  require(values.forall(p => p > 0 && p <= 65535) && values.distinct.size == values.size, "developer ports must be distinct and in 1..65535")
}

private[dev] abstract class ServerRole[F[+_, +_]: IO2](name: String, port: Int, server: LocalServer, host: LocalHost[F], log: LogIO2[F])
  extends RoleService[[A] =>> F[Throwable, A]] {
  final def start(args: EntrypointArgs): Lifecycle[[A] =>> F[Throwable, A], Unit] =
    host.start(name, port, server).evalMap { listening =>
      val origin = listening.origin
      val credential = listening.credential.toString
      log.info(s"Developer API ready: $name $origin $credential")
    }
}

final class Haystack[F[+_, +_]: IO2](ports: Ports, @Id(Haystack.id) server: LocalServer, host: LocalHost[F], log: LogIO2[F])
  extends ServerRole[F](Haystack.id, ports.haystack, server, host, log)
object Haystack extends RoleDescriptor { final val id = "haystack" }
final class Manure[F[+_, +_]: IO2](ports: Ports, @Id(Manure.id) server: LocalServer, host: LocalHost[F], log: LogIO2[F])
  extends ServerRole[F](Manure.id, ports.manure, server, host, log)
object Manure extends RoleDescriptor { final val id = "manure" }
final class Chronicle[F[+_, +_]: IO2](ports: Ports, @Id(Chronicle.id) server: LocalServer, host: LocalHost[F], log: LogIO2[F])
  extends ServerRole[F](Chronicle.id, ports.chronicle, server, host, log)
object Chronicle extends RoleDescriptor { final val id = "chronicle" }
final class Blabber[F[+_, +_]: IO2](ports: Ports, @Id(Blabber.id) server: LocalServer, host: LocalHost[F], log: LogIO2[F])
  extends ServerRole[F](Blabber.id, ports.blabber, server, host, log)
object Blabber extends RoleDescriptor { final val id = "blabber" }

object DeveloperPlugin extends PluginDef {
  def roles[F[+_, +_]: TagKK]: RoleModuleDef = new RoleModuleDef {
    makeRole[Haystack[F]]
    makeRole[Manure[F]]
    makeRole[Chronicle[F]]
    makeRole[Blabber[F]]
  }
  include(roles[zio.IO])
  include(new ConfigModuleDef { makeConfig[Ports]("developer") })
  make[LocalServer].named(Haystack.id).from[haystack.Development]
  make[LocalServer].named(Manure.id).from[manure.Development]
  make[LocalServer].named(Chronicle.id).from[chronicle.Development]
  make[LocalServer].named(Blabber.id).from[blabber.Development]
  make[LocalHost[zio.IO]].fromResource((shutdown: AppShutdownInitiator) => LocalProcess.managed(shutdown))
}

object Launcher extends RoleAppMain.LauncherBIO[zio.IO] {
  override protected def pluginConfig: PluginConfig = PluginConfig.const(List(DeveloperPlugin))

  // LocalProcess waits for release on the shutdown hook, not on the fiber that reports a failure.
  override protected def shutdownStrategy: AppShutdownStrategy[Task] = new AppShutdownStrategy.BIOShutdownStrategy[zio.IO] {
    private val stop = Promise[Unit]()
    override def awaitShutdown(logger: IzLogger): Task[Unit] = ZIO.fromFuture(_ => stop.future)
    override def releaseAwaitLatch(): Unit = { stop.trySuccess(()); () }
  }

  override def main(args: Array[String]): Unit = {
    val selected = if (args.exists(_.startsWith(":"))) args else args ++ Array(Haystack.id, Manure.id, Chronicle.id, Blabber.id).map(":" + _)
    super.main(selected)
  }
}
