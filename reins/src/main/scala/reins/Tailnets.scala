package reins

import distage.Lifecycle
import izumi.functional.bio.{Error2, F, Primitives2}
import reins.api.{NetworkRequest, NetworkState, NetworkStatus}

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
  final class Dummy[F[+_, +_]: Error2: Primitives2] extends Lifecycle.LiftF[F[Nothing, _], Gateway[F]](for {
    active <- F.mkRef(Set.empty[Owner])
  } yield new Gateway[F] {
    private val off = NetworkStatus(NetworkState.Off, "")
    def exchange(owner: Owner, request: NetworkRequest): F[NetworkError, NetworkStatus] = request match {
      case NetworkRequest.Status() => active.get.map { all =>
        if (all.contains(owner)) NetworkStatus(NetworkState.Online, s"https://reins-${owner.actor.take(12)}.example.test") else off
      }
      case NetworkRequest.Connect(_) => active.modify { all =>
        if (all.contains(owner)) (Left(NetworkError.Conflict), all)
        else (Right(NetworkStatus(NetworkState.Connecting, "")), all + owner)
      }.flatMap(result => F.fromEither(result))
      case NetworkRequest.Disconnect() => active.update_(_ - owner).as(off)
    }
  })
}
