package chronicle

import java.net.{InetAddress,ServerSocket}
import java.util.concurrent.ThreadLocalRandom
import scala.util.{Try,Using}

/** Ports for servers that must be configured with their port before they bind it (a configured origin names it).
  *
  * A port that the kernel gives for port 0 comes from its range for outgoing connections (Linux 32768 to 60999,
  * macOS 49152 to 65535, unless a host changes it). Once released it can be given to any connection opened in the
  * same network namespace, and the suites of a lane open thousands to their databases: the server's later bind
  * then fails with "Address already in use" (seen in PoolWiringTest). A port below those ranges is taken only by a
  * socket that binds it by number, here another server of a suite, so two picks collide only if they draw the same
  * one of twenty thousand numbers in the moments between a pick and its bind. */
object TestPorts {
  private val First=10000
  private val Last=29999
  private val Probes=1000
  /** A port below the kernel's ranges for outgoing connections that could be bound on the loopback address now. */
  def free(): Int =
    Iterator.fill(Probes)(ThreadLocalRandom.current().nextInt(First,Last+1))
      .find(port => Try(Using.resource(new ServerSocket(port,1,InetAddress.getLoopbackAddress))(_ => ())).isSuccess)
      .getOrElse(throw new IllegalStateException(s"no port from $First to $Last could be bound in $Probes probes"))
}
