package chronicle.storage.clickhouse

import chronicle.{NativeRelease, NativeStoreSettings}
import chronicle.TransferCommandBindings.{FilesOpener, Opener}
import io.circe.{Decoder, HCursor}

/** ClickHouse's release decisions, and nothing else ([[NativeRelease]]). In this revision ClickHouse is NOT released: the
  * public selector refuses it, its verbs have no route, both of its `migrate-store` slots are empty, and the hosting modules
  * veto it (`nix/lib/chronicle-clickhouse-release.nix`). Its release changes this file and ClickHouse's own, never a common
  * file:
  *  - `selection`: `Admitted` with the route of its verbs (`Main.ownedServing` and `Main.ownedCommand`), whose `known` names
  *    its failures foreground and background (`ClickHouseSelectedFailures.launcher`);
  *  - `settings`: what ClickHouse makes of its validated section, an inherited directory among it
  *    (`NativeStoreSettings.Placement.Inherited`, from a dedicated member read here, with its named failures);
  *  - `storeTransfer`, `filesTransfer`: each slot only once that placement's rehearsal is merged. */
private[chronicle] object ClickHouseRelease extends NativeRelease {
  /** The selector's refusal while ClickHouse is not released: what remains, in the operator's words. */
  private[chronicle] val Unbuilt = "storage clickhouse is not built for serving: the archive index, embedding progress and session vector widths; second-space rules; checkpoint reuse precedence and cleanup of staged or obsolete rows; serving wiring"

  val selection: NativeRelease.Selection = NativeRelease.Selection.Refused(Unbuilt)

  /** The ClickHouse settings the server takes from a validated section: as read (ordinary placements only). */
  def settings(cursor: HCursor, read: NativeStoreSettings.ClickHouse): Decoder.Result[NativeStoreSettings.ClickHouse] = Right(read)
  /** The failures of `settings` that name their member: none. */
  val namedFailures: Set[String] = Set.empty

  val storeTransfer: Option[Opener] = None
  val filesTransfer: Option[FilesOpener] = None
}
