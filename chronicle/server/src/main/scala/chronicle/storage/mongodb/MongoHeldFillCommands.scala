package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.{DomainError, HeldFillWalk}
import java.util.UUID

/** Operator operation for a kept, joined native deployment. No CLI, selector, or catalogue registration. */
private[mongodb] final class MongoHeldFillCommands(settings: MongoSearchReady.Settings, resolution: MongoSearchStartup.Resolved,
    reader: MongoHeldReading) {
  def fill(limits: HeldFillWalk.Limits)(report: (UUID, HeldFillWalk.Result) => Unit): IO[Boolean] = settings.placement match {
    case MongoSearchReady.Placement.Native => MongoSearchReady.reopen(settings, resolution).use { ready =>
      val lane = new MongoHeldFillWalk(ready.storage, ready.startup.catalog, resolution, reader)
      HeldFillWalk.run(lane, limits.sources, limits.advances, limits.revisits)(report)
    }
    case _: MongoSearchReady.Placement.Disk => IO.raiseError(DomainError("file-placement", "held fill requires native MongoDB placement"))
  }
}
