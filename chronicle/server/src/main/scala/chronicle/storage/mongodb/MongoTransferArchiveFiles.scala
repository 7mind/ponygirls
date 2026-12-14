package chronicle.storage.mongodb

import chronicle.storage.files.RootBinding
import ponygirls.mongodb.MongoStore
import MongoTransferArchiveExtents.RootBorrow
import MongoTransferExtentImport.{ImportLimits, Inventory}

/** The Files branch of the Archive family: an archive whose upload bytes lie in a directory. */
private[mongodb] object MongoTransferArchiveFiles {
  /** What the branch holds, for the lifetime of the caller's borrow: the root the archive is bound to, the target's
    * store (for the independent readback), the lent point reads, the real paged inventory of the same root and the
    * stated limits. Build it inside the borrow's scope and drop it with the borrow. */
  final class Placement(val root: RootBinding, val store: MongoStore, val borrow: RootBorrow, val inventory: Inventory, val limits: ImportLimits)
}
