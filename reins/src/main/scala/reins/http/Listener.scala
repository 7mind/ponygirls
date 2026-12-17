package reins.http

import cats.effect.IO
import com.comcast.ip4s.{Host, Port}
import distage.Lifecycle
import org.http4s.ember.server.EmberServerBuilder
import reins.Wire

final case class ListenConfig(port: Int)
final case class Listener(port: Int)

object Listener {
  // Both TLS edges (the direct reverse proxy and tsnet) run on this host.
  final class Loopback[F[+_, +_]](config: ListenConfig, routes: Routes, boundary: Boundary[F])
    extends Lifecycle.Of[F[Throwable, _], Listener](boundary.manage(
      EmberServerBuilder.default[IO]
        .withHost(Host.fromString("127.0.0.1").get)
        .withPort(Port.fromInt(config.port).get)
        .withMaxWebSocketMessageSize(Wire.FrameBytes)
        .withHttpWebSocketApp(routes.app)
        .build.map(server => Listener(server.address.getPort))
    ))
}
