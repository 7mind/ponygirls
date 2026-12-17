package reins

import distage.Lifecycle
import izumi.distage.roles.model.{RoleDescriptor, RoleService}
import izumi.functional.bio.Applicative2
import izumi.fundamentals.platform.cli.model.EntrypointArgs
import logstage.LogIO2
import reins.http.Listener

final class ServerRole[F[+_, +_]: Applicative2](server: Listener, log: LogIO2[F]) extends RoleService[F[Throwable, _]] {
  def start(roleParameters: EntrypointArgs): Lifecycle[F[Throwable, _], Unit] =
    Lifecycle.liftF(log.info(s"Reins listening on loopback ${server.port}"))
}
object ServerRole extends RoleDescriptor {
  final val id = "reins-server"
}
