package reins

import distage.Lifecycle
import izumi.functional.bio.{Clock2, Entropy2, F, Panic2, Primitives2, Promise2}
import reins.api.{ClientFrame, Failure, ServerFrame}

enum Side { case Browser, Bridge }
final case class Owner(actor: String)
final case class Peer private[reins] (owner: Owner, id: String)

trait Relay[F[+_, +_]] {
  def open(owner: Owner, side: Side): F[Failure, Peer]
  def receive(peer: Peer, frame: ClientFrame): F[Failure, Unit]
  def next(peer: Peer): F[Nothing, Option[ServerFrame]]
  def pulse(peer: Peer): F[Nothing, Unit]
  def close(peer: Peer): F[Nothing, Unit]
}

object Relay {
  private type Wake[F[+_, +_]] = Promise2[F, Nothing, Unit]
  private final case class Account[F[+_, +_]](room: Room, waiting: Map[String, Wake[F]])

  final class Live[F[+_, +_]: Panic2: Primitives2](entropy: Entropy2[F], clock: Clock2[F])
    extends Lifecycle.LiftF[F[Nothing, _], Relay[F]](for {
      accounts <- F.mkRef(Map.empty[Owner, Account[F]])
    } yield new Relay[F] {
      private def account(state: Map[Owner, Account[F]], owner: Owner): Account[F] =
        state.getOrElse(owner, Account[F](Room.Empty, Map.empty))

      // Publish state and notify the exact readers that were waiting on it.
      // A cancellation between those actions would strand a writer indefinitely.
      private def change[A](owner: Owner)(run: Room => (A, Room)): F[Nothing, A] = F.uninterruptible {
        accounts.modify { state =>
          val old = account(state, owner)
          val (value, room) = run(old.room)
          val (notify, waiting) = old.waiting.partition((id, _) => room.ready(id))
          val updated = if (room.empty) state - owner else state.updated(owner, Account(room, waiting))
          ((value, notify.values.toList), updated)
        }.flatMap { (value, wake) => F.traverse_(wake)(_.succeed(()).void).as(value) }
      }

      def open(owner: Owner, side: Side): F[Failure, Peer] = for {
        uuid <- entropy.nextUUID()
        peer = Peer(owner, uuid.toString)
        result <- change(owner) { room =>
          val opened = room.open(peer.id, side)
          (opened.map(_ => peer), opened.getOrElse(room))
        }
        accepted <- F.fromEither(result)
      } yield accepted

      def receive(peer: Peer, frame: ClientFrame): F[Failure, Unit] = for {
        now <- clock.monotonicNano
        result <- change(peer.owner) { old =>
          val room = old.expire(now)
          val received = room.receive(peer.id, frame, now)
          (received.map(_ => ()), received.getOrElse(room))
        }
        _ <- F.fromEither(result)
      } yield ()

      // One consumer per peer. Registration and the empty check are the same
      // atomic operation, including when a disconnect races the first read.
      def next(peer: Peer): F[Nothing, Option[ServerFrame]] = for {
        wake <- F.mkLatch
        _ <- pulse(peer)
        read <- accounts.modify { state =>
          val a = account(state, peer.owner)
          if (!a.room.contains(peer.id)) (F.pure(Option.empty[ServerFrame]), state)
          else if (a.room.ready(peer.id)) {
            val (frame, remaining) = a.room.take(peer.id)
            (F.pure(frame), state.updated(peer.owner, a.copy(room = remaining)))
          } else {
            val waiting = a.waiting.updated(peer.id, wake)
            (wake.await.flatMap(_ => next(peer)), state.updated(peer.owner, a.copy(waiting = waiting)))
          }
        }
        value <- read
      } yield value

      def pulse(peer: Peer): F[Nothing, Unit] = clock.monotonicNano.flatMap { now =>
        change(peer.owner)(room => ((), room.expire(now)))
      }
      def close(peer: Peer): F[Nothing, Unit] = change(peer.owner)(room => ((), room.close(peer.id)))
    })
}
