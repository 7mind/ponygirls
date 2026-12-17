package chronicle.storage.mongodb

import cats.effect.{FiberIO, IO}

private[mongodb] object CancelWhileBlocked {
  // Starting a canceller only schedules it. In cats-effect 3.7.1 IOFiber.cancel marks the fiber
  // before its first asynchronous wait. Run that part now, release the held operation, then wait.
  def apply(fiber: FiberIO[?])(release: IO[Unit]): IO[Unit] =
    IO.defer(fiber.cancel.syncStep(Int.MaxValue).to[IO]).flatMap { pending =>
      release *> pending.fold(identity, IO.pure)
    }
}
