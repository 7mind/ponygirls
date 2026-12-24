package reins

import distage.Lifecycle
import izumi.functional.bio.{Error2, F, Primitives2}
import reins.api.{NetworkFailure, NetworkRequest, NetworkState, NetworkStatus}

enum NetworkError { case Invalid, Conflict, Unavailable, Uncertain }

trait Tailnets[F[+_, +_]] {
  def change(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus]
}
object Tailnets {
  final class Live[F[+_, +_]: Error2](gateway: Gateway[F]) extends Tailnets[F] {
    def change(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus] = request match {
      case NetworkRequest.Connect(key) if !key.matches("tskey-auth-[A-Za-z0-9_-]{1,512}") => F.fail(NetworkError.Invalid)
      case _ => gateway.exchange(owner, request)
    }
  }
}

trait Gateway[F[+_, +_]] {
  def exchange(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus]
}
object Gateway {
  /** The key that the stand-in tailnets refuse: this one and the gateway's `--dummy` mode. */
  val RefusedKey = "tskey-auth-refused"

  final class Dummy[F[+_, +_]: Error2: Primitives2] extends Lifecycle.LiftF[F[Nothing, _], Gateway[F]](for {
    nodes <- F.mkRef(Map.empty[Owner, NetworkStatus])
  } yield new Gateway[F] {
    private val off = NetworkStatus(NetworkState.Off, "", None, None)
    private def settled(owner: Owner, key: String) =
      if (key == RefusedKey) NetworkStatus(NetworkState.Failed, "", Some(NetworkFailure.Refused), Some("invalid key: the stand-in tailnet refuses this key"))
      else NetworkStatus(NetworkState.Online, s"https://reins-${owner.actor.take(12)}.example.test", None, None)
    def exchange(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus] = request match {
      case NetworkRequest.Status() => nodes.get.map(_.getOrElse(owner, off))
      case NetworkRequest.Connect(key) => nodes.modify { all =>
        if (all.contains(owner)) (Left(NetworkError.Conflict), all)
        else (Right(NetworkStatus(NetworkState.Connecting, "", None, None)), all + (owner -> settled(owner, key)))
      }.flatMap(result => F.fromEither(result))
      case NetworkRequest.Disconnect() => nodes.update_(_ - owner).as(off)
    }
  })
}
