package chronicle.storage.mongodb

import chronicle.{StorageFailure, StorageFailureClass}
import ponygirls.mongodb.MongoStore

/** What one unit of the storage may write: so many documents, and so many index entries, where the `_id` of a
  * document, each of its collection's indexes and every element of an indexed array is an entry.
  *
  * The reason is `shared/mongodb-runtime/README.md`, ''What a unit can hold'': the server keeps everything a
  * transaction wrote in its cache until the commit, and with a cache of 1 GiB a transaction failed from about 200 000
  * documents and index entries together, and not with one answer: `unit-too-large`, a writer's conflict that fails
  * again each time the unit is made again, or a statement that stalls until the server ends the transaction. So a
  * unit is bounded by what the storage puts into it: a concern counts what its unit is about to write and refuses
  * beyond the bounds itself, before the unit's first write ([[admit]]), or writes several units. */
final case class UnitBounds(documents: Int, indexEntries: Int) {
  /** Refuses a unit that is about to write `documents` documents and `indexEntries` index entries where either is
    * beyond its bound: a storage failure of the class `UnitTooLarge` (state [[UnitBounds.State]]). It is called
    * before the unit's first write, so nothing of the unit exists; the same work made again is refused again. */
  def admit(documents: Long, indexEntries: Long): Unit = if (documents > this.documents || indexEntries > this.indexEntries)
    throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(UnitBounds.State), new IllegalStateException(
      s"a unit would write $documents documents and $indexEntries index entries, and one unit of this store writes at most ${this.documents} and ${this.indexEntries}"))
}
object UnitBounds {
  /** The runtime's bound for a store on it (`MongoStore.UnitDocuments`, `UnitIndexEntries`): 25 000 documents and
    * 100 000 index entries, an eighth and a half of what failed a transaction there. */
  val production: UnitBounds = UnitBounds(MongoStore.UnitDocuments, MongoStore.UnitIndexEntries)
  /** The state of the storage's refusal of a unit beyond its bounds. */
  val State = "unit-bounds"
}

/** The bounds that the storage's units keep, as its constructor is given them, so that a suite can make them small:
  * what any unit may write ([[UnitBounds]]), and each concern's own, which the concern declares in its own file.
  *
  * '''The storage's count is the one that bounds its units.''' A concern adds up what its unit is about to write, and
  * `unit` refuses the unit before its first write ([[UnitBounds.admit]]). The store of units keeps a count of its
  * own for a unit, of what the stores in that unit declare to it (`WriteUnit.admit`, bounded by
  * `MongoLimits.unitDocuments` and `unitIndexEntries`), and counts nothing by itself. The storage never declares to
  * it: every refusal of a unit of the storage is decided before the unit's first write, and a declaration inside
  * the unit would count the same documents a second time and refuse nothing that `unit` had admitted. That is so
  * only while `unit` admits no more than the store's limits do, so a storage is made with no other limits:
  * [[MongoStorage]] refuses them at its construction, `IllegalArgumentException`, by the documents or by the index
  * entries. */
final case class Limits(unit: UnitBounds, content: ContentLimits, jobs: JobLimits, publications: PublicationLimits, search: SearchLimits)
object Limits {
  val production: Limits = Limits(UnitBounds.production, ContentLimits.production, JobLimits.production, PublicationLimits.production, SearchLimits.production)
}
