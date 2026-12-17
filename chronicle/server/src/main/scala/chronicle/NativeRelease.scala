package chronicle

import cats.effect.{ExitCode, IO}
import chronicle.TransferCommandBindings.{FilesOpener, Opener}
import chronicle.storage.clickhouse.ClickHouseRelease
import chronicle.storage.mongodb.MongoRelease
import ponygirls.runtime.StartFailure
import ponygirls.storage.Store

/** The release decisions of ONE native store, held in that store's own leaf (`storage/mongodb/MongoRelease.scala`,
  * `storage/clickhouse/ClickHouseRelease.scala`) and nowhere else: whether the public selector admits it, the route its
  * verbs take once admitted, and its two transfer slots. The common files read the leaves through this registration,
  * which is closed and decided at compile time: no option, file, system property, environment variable or discovery
  * releases a store, and no leaf is consulted for another store's choice. A store's release changes its leaf, not a
  * common file. The validated settings a store's leaf refines are [[NativeStoreSettings]]'s (its `settings` member). */
private[chronicle] trait NativeRelease {
  def selection: NativeRelease.Selection
  /** The released `migrate-store` openers: a store's Store placement and its Files placement, each its own slot. */
  def storeTransfer: Option[Opener]
  def filesTransfer: Option[FilesOpener]
}

private[chronicle] object NativeRelease {
  enum Selection {
    /** The selector refuses the store in `config`, naming `reason`, before any other member is read. */
    case Refused(reason: String)
    /** The selector admits the store; its verbs take `route`. */
    case Admitted(route: Owned)
  }

  /** The verbs of a store whose release admits it, over the file `Main` read once in its stage `config`, after `Main` judged
    * what it judges of a verb's arguments before reading a file. PostgreSQL and memory keep `Main`'s own route. */
  trait Owned {
    /** The verbs beyond `Main`'s own that the store answers; for every other store `Main` answers them with its usage. */
    def verbs: Set[String]
    /** `verb`, with the arguments after the configuration's path, over `file`. */
    def run(verb: String, arguments: List[String], file: ConfigFile, serve: ConfigFile => IO[ExitCode]): IO[ExitCode]
    /** The names of what fails on this route, in the foreground and in the background, before the common names. */
    def known: StartFailure.Known
  }

  /** The leaf of a native choice. */
  def of(choice: Store.AxisChoiceDef): Option[NativeRelease] = choice match {
    case Store.Mongo => Some(MongoRelease)
    case Store.ClickHouse => Some(ClickHouseRelease)
    case _ => None
  }
  private def leafOf(settings: NativeStoreSettings): NativeRelease = settings match {
    case _: NativeStoreSettings.Mongo => MongoRelease
    case _: NativeStoreSettings.ClickHouse => ClickHouseRelease
  }
  private def leaves: Set[NativeRelease] = Set(MongoRelease, ClickHouseRelease)
  private def admitted: Set[Owned] = leaves.flatMap(_.selection match {
    case Selection.Admitted(route) => Some(route)
    case _: Selection.Refused => None
  })

  /** The selector's refusals of the stores that are not released (named failures of the configuration's reader). */
  def refusals: Set[String] = leaves.flatMap(_.selection match {
    case Selection.Refused(reason) => Some(reason)
    case _: Selection.Admitted => None
  })
  /** The route of a validated file: its store's, when that store's release admits it. */
  def owned(file: ConfigFile): Option[Owned] = file.nativeStore.map(leafOf).flatMap(_.selection match {
    case Selection.Admitted(route) => Some(route)
    case _: Selection.Refused => None
  })
  /** Whether a released store answers `verb`, which `Main`'s own route does not know. */
  def claims(verb: String): Boolean = admitted.exists(_.verbs(verb))
}
