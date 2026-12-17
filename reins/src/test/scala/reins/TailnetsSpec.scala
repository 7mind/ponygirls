package reins

import distage.StandardAxis.Repo
import distage.plugins.PluginConfig
import distage.Activation
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.Spec2
import reins.api.{NetworkRequest, NetworkState, NetworkStatus}
import zio.{IO, ZIO}

abstract class TailnetsContract extends Spec2[IO] {
  import NetworkRequest.*
  private val first = Owner("a" * 64)
  private val second = Owner("b" * 64)
  private val synthetic = Connect("tskey-auth-" + ("x" * 48))

  "Tailnet setup" should {
    "isolate connections, refuse replacement, and forget only the requesting owner's node" in { (nodes: Tailnets[IO]) =>
      for {
        empty <- nodes.change(first, Status())
        accepted <- nodes.change(first, synthetic)
        duplicate <- nodes.change(first, synthetic).either
        other <- nodes.change(second, Status())
        _ <- nodes.change(second, synthetic)
        disconnected <- nodes.change(second, Disconnect())
        firstStatus <- nodes.change(first, Status())
        ended <- nodes.change(first, Disconnect())
        after <- nodes.change(first, Status())
        _ <- ZIO.succeed {
          assert(empty == NetworkStatus(NetworkState.Off, ""))
          assert(Set[NetworkState](NetworkState.Connecting, NetworkState.Online).contains(accepted.state))
          assert(duplicate == Left(NetworkError.Conflict))
          assert(other == empty && disconnected == empty && ended == empty && after == empty)
          assert(firstStatus.state == NetworkState.Online && firstStatus.url.startsWith("https://"))
        }
      } yield ()
    }
    "reject a non-auth key without creating a node" in { (nodes: Tailnets[IO]) =>
      val owner = Owner("c" * 64)
      for {
        error <- nodes.change(owner, Connect("tskey-api-not-an-enrollment-key")).either
        after <- nodes.change(owner, Status())
        _ <- ZIO.succeed(assert(error == Left(NetworkError.Invalid) && after.state == NetworkState.Off))
      } yield ()
    }
  }
}

final class TailnetsDummy extends TailnetsContract {
  override protected def config: TestConfig = super.config.copy(
    pluginConfig = PluginConfig.const(List(NetworkPlugin)),
    activation = super.config.activation ++ Activation(Repo -> Repo.Dummy),
  )
}
