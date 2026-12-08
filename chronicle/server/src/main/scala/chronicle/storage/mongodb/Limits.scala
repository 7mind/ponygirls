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
  * what any unit may write ([[UnitBounds]]), and each concern's own, which the concern declares in its own file. */
final case class Limits(unit: UnitBounds, content: ContentLimits, jobs: JobLimits, publications: PublicationLimits, search: SearchLimits)
object Limits {
  val production: Limits = Limits(UnitBounds.production, ContentLimits.production, JobLimits.production, PublicationLimits.production, SearchLimits.production)
}
