package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.HeldFillWalk
import java.util.UUID

/** Operator operation for a kept, joined deployment: native placement, the ordinary disk placement, or the directory of a completed
  * Files import, each on the strict acquisition `open` that its route gives. The walk is built over the check of THAT acquisition
  * ([[MongoSearchReady.check]]), so that every deciding snapshot and writer of the walk is judged by the authority its acquisition
  * holds; no placement is refused here and none is a fallback. No CLI, selector, or catalogue registration. */
private[mongodb] final class MongoHeldFillCommands(reader: MongoHeldReading, open: cats.effect.Resource[IO, MongoSearchReady]) {
  def this(settings: MongoSearchReady.Settings, resolution: MongoSearchStartup.Resolved, reader: MongoHeldReading) =
    this(reader, MongoSearchReady.reopen(settings, resolution))

  def fill(limits: HeldFillWalk.Limits)(report: (UUID, HeldFillWalk.Result) => Unit): IO[Boolean] = open.use { ready =>
    val lane = new MongoHeldFillWalk(ready.storage, ready.startup.catalog, ready.check, reader)
    HeldFillWalk.run(lane, limits.sources, limits.advances, limits.revisits)(report)
  }
}
