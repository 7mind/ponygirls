package reins

import izumi.distage.testkit.scalatest.Spec2
import ponygirls.wire.Ueba
import reins.api.{GatewayReply, NetworkFailure, NetworkState, NetworkStatus}
import zio.{IO, ZIO}

final class UnixGatewaySpec extends Spec2[IO] {
  private def encoded(reply: GatewayReply): Array[Byte] = Ueba.encode(GatewayReply.codecUeba, reply)
  private def failed(reason: String = "", detail: Option[String] = None) =
    UnixGateway.decode(encoded(GatewayReply.Status(NetworkState.Failed, "", Option.when(reason.nonEmpty)(reason), detail)))
  private def status(failure: Option[NetworkFailure], detail: Option[String]) =
    Some(Right(NetworkStatus(NetworkState.Failed, "", failure, detail)))

  "A reply of the tailnet gateway" should {
    "carry the reason of a failure, and the coordination server's words with a refusal only" in { () =>
      ZIO.succeed {
        assert(failed("refused", Some("invalid key: no such key")) ==
          status(Some(NetworkFailure.Refused), Some("invalid key: no such key")))
        assert(failed("refused") == status(Some(NetworkFailure.Refused), None))
        assert(failed("timeout", Some("not a refusal")) == status(Some(NetworkFailure.Timeout), None))
        assert(failed() == status(None, None))
      }
    }
    "leave the failure unexplained when a newer gateway names a reason this server does not know" in { () =>
      ZIO.succeed(assert(failed("not-known-here", Some("anything")) == status(None, None)))
    }
    "not be accepted when the refusal's words are longer than the gateway's bound, empty, not printable or not text" in { () =>
      ZIO.succeed {
        assert(failed("refused", Some("x" * 200)).isDefined)
        assert(failed("refused", Some("x" * 201)).isEmpty)
        assert(failed("refused", Some("")).isEmpty)
        assert(failed("refused", Some("two\nlines")).isEmpty)
        val valid = encoded(GatewayReply.Status(NetworkState.Failed, "", Some("refused"), Some("x")))
        assert(UnixGateway.decode(valid.updated(valid.length - 1, 0xff.toByte)).isEmpty)
      }
    }
    "carry no failure with another state" in { () =>
      ZIO.succeed(assert(UnixGateway.decode(encoded(GatewayReply.Status(NetworkState.Off, "", Some("refused"), Some("stale")))) ==
        Some(Right(NetworkStatus(NetworkState.Off, "", None, None)))))
    }
    "refuse legacy and concatenated replies, or a status with an unsafe URL" in { () =>
      val off = encoded(GatewayReply.Status(NetworkState.Off, "", None, None))
      ZIO.succeed {
        assert(UnixGateway.decode("""{"state":"off","url":""}""".getBytes(java.nio.charset.StandardCharsets.UTF_8)).isEmpty)
        assert(UnixGateway.decode(off ++ off).isEmpty)
        assert(UnixGateway.decode(encoded(GatewayReply.Status(NetworkState.Online, "http://unsafe", None, None))).isEmpty)
      }
    }
  }
}
