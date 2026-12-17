package haystack.application

import cats.effect.IO
import haystack.{CheckedIO, CheckedIOError, ItemApi, ItemModule, RepositoryItems}
import haystack.storage.ItemRepository
import java.time.Instant

object TestItems {
  def apply(repo: ItemRepository): ItemApi = apply(repo, (_, _) => IO.unit, IO.realTimeInstant)

  def apply(repo: ItemRepository, changed: (String, Long) => IO[Unit], clock: IO[Instant]): ItemApi =
    new ItemService.Impl[CheckedIO](new RepositoryItems(repo), ItemModule.notifications(changed), clock.map(Right(_)))(using new CheckedIOError)
}
