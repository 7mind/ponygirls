package chronicle

import cats.effect.{IO, Resource}
import storage.transfer.{Fixtures, StoreTransferRunnerContract}

class StoreTransferRunnerTest extends StoreTransferRunnerContract {
  protected def pair(data: Fixtures.Seed, options: Fixtures.Options): Resource[IO, Fixtures.Pair] =
    Fixtures.memory(data, options)
}
