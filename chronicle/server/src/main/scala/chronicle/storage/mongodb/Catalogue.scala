package chronicle.storage.mongodb

import chronicle.DomainError
import org.bson.BsonInt32
import ponygirls.mongodb.{Direct, Doc, Index, ReadUnit, Reads, WriteUnit, Writes}

/** A collection of the store as its concern declares it: its name, and its indexes beside the one of `_id`. Every
  * collection of Chronicle's begins with `ch_`. A unit reaches a collection through its declaration ([[in]]), so that
  * no document is kept in a collection that a start does not make, and every read by something else than `_id` goes
  * through an index declared here. */
private[mongodb] final case class Collection(name: String, indexes: Vector[Index]) {
  def in(unit: ReadUnit): Reads = unit.in(name)
  def in(unit: WriteUnit): Writes = unit.in(name)
  /** The index entries of one document of the collection where none of its indexes is over an array: its `_id` and
    * one for each index ([[UnitBounds]]). */
  def entries: Int = 1 + indexes.size
}

/** The one catalogue of the store's collections: those of the start and the epochs, and each concern's as its file
  * declares them. A start makes them all, with their indexes, by statements that leave what exists as it is: an index
  * that exists under its name with other keys is refused by the server, never replaced, and no upgrade of a layout is
  * built ([[Layout]]). */
private[mongodb] object Catalogue {
  val all: Vector[Collection] = LifecyclePorts.collections ++ ContentPorts.collections ++ FindPorts.collections ++ JobPorts.collections ++
    PublicationPorts.collections ++ SearchPorts.collections ++ ActivityPorts.collections ++ UploadRows.collections ++ Vector(MongoAccountUnits.exclusion, MutationReceipts.collection, PurgedSources.queue, Rebuilds.requests, Rebuilds.members, PartRetiring.cursorRows) ++ Sharing.collections
  require(all.map(_.name).distinct.size == all.size, "two concerns declare a collection of one name")
  /** Makes the collections and the indexes that are missing. Several statements, not atomic: what a failed call made
    * stays, and the next call uses it. */
  def ensure(direct: Direct): Unit = all.foreach(collection => direct.ensure(collection.name, collection.indexes))

  /** Dark joined startup also owns the preparation journal; bare startup does not create it. */
  def ensureJoined(direct: Direct): Unit = {
    ensure(direct)
    val journal = MongoPiecesJournalDocs.collection
    direct.ensure(journal.name, journal.indexes)
  }
}

/** The layout of the store: one document that holds the number of the release's layout, written by the start that
  * lays the store out. A release reads and writes one layout: a store of another number is refused where it is
  * started, `migration-required`, and nothing of it is made, read or written. The number is raised by a change of
  * what a stored document holds, of a collection's name or of an index, once a release has written a store that is
  * kept. None has: the storage is being built, and a concern adds its collections under this number. */
private[mongodb] object Layout {
  val Number = 1
  val collection: Collection = Collection("ch_layout", Vector.empty)
  private val Id = "chronicle"
  private val Field = "number"
  /** What the layout's document says of the store, as a text: the digits of its number, or what the document holds
    * in the number's place, which is a layout this code does not know. None on a store that no start laid out. */
  def held(unit: ReadUnit): Option[String] = collection.in(unit).get(Id).map { document =>
    document.get(Field) match {
      case number: BsonInt32 => number.getValue.toString
      case null => "without a number"
      case other => other.toString
    }
  }
  /** Refuses the store of another layout than this release's. */
  def admit(held: String): Unit = if (held != Number.toString) throw DomainError("migration-required",
    s"this MongoDB store is of layout $held, and this release reads and writes layout $Number: start the release that wrote it")
  /** Refuses, `migration-required`, a store that no start of this release laid out: what a unit asks first that is
    * no start and works only on a store of this release's layout. */
  def require(unit: ReadUnit): Unit = if (!held(unit).contains(Number.toString)) throw DomainError("migration-required",
    "this MongoDB store is not laid out for this release; start this release first")
  /** The layout's document of a store that the unit lays out. */
  def write(unit: WriteUnit): Unit = collection.in(unit).insert(Doc("_id" -> Doc.text(Id), Field -> Doc.int(Number)))
}
