package reins

import distage.StandardAxis.Repo
import distage.plugins.PluginConfig
import distage.Activation
import izumi.distage.testkit.model.TestConfig
import izumi.distage.testkit.scalatest.Spec2
import reins.api.{NetworkFailure, NetworkRequest, NetworkState, NetworkStatus}
import zio.{Duration, IO, ZIO}

abstract class TailnetsContract extends Spec2[IO] {
  import NetworkRequest.*
  private val first = Owner("a" * 64)
  private val second = Owner("b" * 64)
  private val synthetic = Connect("tskey-auth-" + ("x" * 48))
  private val off = NetworkStatus(NetworkState.Off, "", None, None)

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
          assert(empty == off)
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
    "report a refused key with the tailnet's words, and keep the enrollment until its owner removes it" in { (nodes: Tailnets[IO]) =>
      val owner = Owner("d" * 64)
      for {
        _ <- nodes.change(owner, Connect(Gateway.RefusedKey))
        settled <- nodes.change(owner, Status()).repeatUntil(_.state != NetworkState.Connecting)
          .timeoutFail(NetworkError.Unavailable)(Duration.fromSeconds(5))
        again <- nodes.change(owner, synthetic).either
        removed <- nodes.change(owner, Disconnect())
        _ <- ZIO.succeed {
          assert(settled.state == NetworkState.Failed && settled.url.isEmpty)
          assert(settled.failure.contains(NetworkFailure.Refused) && settled.detail.exists(_.nonEmpty))
          assert(again == Left(NetworkError.Conflict))
          assert(removed == off)
        }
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
