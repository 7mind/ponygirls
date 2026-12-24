package reins

import izumi.distage.testkit.scalatest.Spec2
import reins.api.{NetworkFailure, NetworkState, NetworkStatus}
import zio.{IO, ZIO}

final class UnixGatewaySpec extends Spec2[IO] {
  private def failed(rest: String) = UnixGateway.decode(s"""{"state":"failed","url":""$rest}""")
  private def status(failure: Option[NetworkFailure], detail: Option[String]) =
    Some(Right(NetworkStatus(NetworkState.Failed, "", failure, detail)))

  "A reply of the tailnet gateway" should {
    "carry the reason of a failure, and the coordination server's words with a refusal only" in { () =>
      ZIO.succeed {
        assert(failed(""","reason":"refused","detail":"invalid key: no such key"""") ==
          status(Some(NetworkFailure.Refused), Some("invalid key: no such key")))
        assert(failed(""","reason":"refused"""") == status(Some(NetworkFailure.Refused), None))
        assert(failed(""","reason":"timeout","detail":"not a refusal"""") == status(Some(NetworkFailure.Timeout), None))
        assert(failed("") == status(None, None))
      }
    }
    "leave the failure unexplained when a newer gateway names a reason this server does not know" in { () =>
      ZIO.succeed(assert(failed(""","reason":"not-known-here","detail":"anything"""") == status(None, None)))
    }
    "not be accepted when the refusal's words are longer than the gateway's bound, empty, not printable or not text" in { () =>
      ZIO.succeed {
        assert(failed(s""","reason":"refused","detail":"${"x" * 200}"""").isDefined)
        assert(failed(s""","reason":"refused","detail":"${"x" * 201}"""").isEmpty)
        assert(failed(""","reason":"refused","detail":""""").isEmpty)
        assert(failed(""","reason":"refused","detail":"two\nlines"""").isEmpty)
        assert(failed(""","reason":"refused","detail":7""").isEmpty)
      }
    }
    "carry no failure with another state" in { () =>
      ZIO.succeed(assert(UnixGateway.decode("""{"state":"off","url":"","reason":"refused","detail":"stale"}""") ==
        Some(Right(NetworkStatus(NetworkState.Off, "", None, None)))))
    }
  }
}
