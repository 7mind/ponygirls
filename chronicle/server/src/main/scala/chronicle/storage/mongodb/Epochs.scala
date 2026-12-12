package chronicle.storage.mongodb

import chronicle.{DomainError, StorageFailure, StorageFailureClass}
import com.mongodb.client.model.Filters
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored, WriteUnit}
import scala.concurrent.duration.FiniteDuration

/** The two counters of `AccessEpochs`, each a document of its own: `value`, from 0. A unit that makes a change the
  * security epoch counts advances the counter itself ([[secure]]), so the change and the advance take effect together
  * or not at all: there is no trigger. An effective Chronicle preference change advances both counters. */
private[mongodb] object Epochs {
  val collection: Collection = Collection("ch_epochs", Vector.empty)
  private val Security = "security"
  private val Indexing = "indexing"
  private val Field = "value"
  private def unavailable(counter: String): DomainError = DomainError("security-state", s"$counter epoch is unavailable")
  /** The counter in the unit's state. On a store that no start laid out the reading fails as the store fails, with
    * the store's code of a database that is not laid out. A laid-out store that holds no counter is inconsistent:
    * `security-state`. */
  private def read(unit: ReadUnit, counter: String, within: Option[FiniteDuration]): Long = collection.in(unit).first(within.fold(Query.id(counter))(Query.id(counter).within)) match {
    case Some(document) => Stored(collection.name, document).long(Field)
    case None =>
      if (Layout.held(unit).isEmpty) throw StorageFailure(StorageFailureClass.Fault, Some(MongoFailure.Kind.Layout.code), new IllegalStateException("no start has laid this store out"))
      throw unavailable(counter)
  }
  def security(unit: ReadUnit): Long = read(unit, Security, None)
  def indexing(unit: ReadUnit): Long = read(unit, Indexing, None)
  /** The indexing epoch under the statement's own time bound (`within`; None: the store's bound of a statement): for
    * a read whose port bounds every statement of it. */
  def indexing(unit: ReadUnit, within: Option[FiniteDuration]): Long = read(unit, Indexing, within)
  /** Advances the security epoch by `changes`: the changes this unit made that the epoch counts. Without one nothing
    * is written. `security-state` on a store that holds no counter: none is ever started again. */
  def secure(unit: WriteUnit, changes: Int): Unit = {
    require(changes >= 0, "a unit makes no negative number of changes")
    if (changes > 0) advance(unit, Security, changes.toLong)
  }
  private def advance(unit: WriteUnit, counter: String, delta: Long): Unit =
    if (!collection.in(unit).update(Filters.eq("_id", counter), Doc("$inc" -> Doc(Field -> Doc.long(delta))))) throw unavailable(counter)

  def indexingChanged(unit: WriteUnit): Unit = {
    advance(unit, Security, 1L)
    advance(unit, Indexing, 1L)
  }
  def importExact(unit: WriteUnit, security: Long, indexing: Long): Unit = {
    def install(counter: String, value: Long): Unit =
      collection.in(unit).insert(Doc("_id" -> Doc.text(counter), Field -> Doc.long(value)))
    install(Security, security)
    install(Indexing, indexing)
  }
  /** Both counters at 0 where a store that the unit lays out holds none. */
  def lay(unit: WriteUnit): Unit = List(Security, Indexing).foreach { counter =>
    collection.in(unit).upsert(Filters.eq("_id", counter), Doc("$setOnInsert" -> Doc(Field -> Doc.long(0L))))
  }
}
