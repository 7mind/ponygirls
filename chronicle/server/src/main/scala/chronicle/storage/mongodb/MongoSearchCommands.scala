package chronicle.storage.mongodb

import cats.effect.IO
import chronicle.SearchVerify

/** Mongo-local command operations; the CLI and the active StoreProcess are not assembled here. */
private[chronicle] final class MongoSearchCommands(settings: MongoSearchReady.Settings, resolution: MongoSearchStartup.Resolved) {
  val verify: (Boolean, SearchVerify.Reporting) => IO[Boolean] = (pieces, report) =>
    MongoSearchReady.reopen(settings, resolution).use { ready =>
      val lane = new MongoSearchVerify(ready.storage, ready.startup.catalog, ready.confirm)
      new SearchVerify(lane, IO.sleep(SearchVerify.SecondLookPause)).run(pieces, report)
    }
}
