package chronicle.storage.mongodb

import chronicle.{NativeRelease, NativeStoreSettings}
import chronicle.TransferCommandBindings.{FilesOpener, Opener}
import io.circe.{Decoder, HCursor}

/** MongoDB's release decisions, and nothing else ([[NativeRelease]]). In this revision MongoDB is NOT released: the public
  * selector refuses it, its verbs have no route, both of its `migrate-store` slots are empty, and the hosting modules veto it
  * (`nix/lib/chronicle-mongodb-release.nix`). Its release changes this file and MongoDB's own, never a common file:
  *  - `selection`: `Admitted` with the route of its verbs (the dark dispatch `MongoDarkDispatch.run` over the file `Main` read,
  *    `Main.servedOwned` and `Main.strict` beneath it), whose `known` names its failures foreground and background;
  *  - `settings`: what MongoDB makes of its validated section, an inherited directory among it
  *    (`NativeStoreSettings.Placement.Inherited`, from a dedicated member read here, with its named failures);
  *  - `storeTransfer`, `filesTransfer`: each slot only once that placement's rehearsal is merged. */
private[chronicle] object MongoRelease extends NativeRelease {
  /** The selector's refusal while MongoDB is not released: what remains, in the operator's words. */
  private[chronicle] val Unbuilt = "storage mongodb is not built for serving: the archive index; second-space rules; serving wiring"

  val selection: NativeRelease.Selection = NativeRelease.Selection.Refused(Unbuilt)

  /** The MongoDB settings the server takes from a validated section: as read (ordinary placements only). */
  def settings(cursor: HCursor, read: NativeStoreSettings.Mongo): Decoder.Result[NativeStoreSettings.Mongo] = Right(read)
  /** The failures of `settings` that name their member: none. */
  val namedFailures: Set[String] = Set.empty

  val storeTransfer: Option[Opener] = None
  val filesTransfer: Option[FilesOpener] = None
}
