package chronicle.storage.mongodb

import chronicle.IndexProfileCatalog
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.conversions.Bson
import ponygirls.mongodb.{Query, ReadUnit, Stored}
import ponygirls.retrieval.{RetrievalError, UnavailableReason}
import scala.collection.immutable.SortedSet

/** An exclusive continuation over source, proof and current restore keys, not a witness of a publication. Each page is judged by the
  * acquired check `check` ([[MongoStrictCheck]]) on its own snapshot; the three-argument constructor is the fixtures'. */
private[mongodb] final class MongoHeldFillDirectory(storage: MongoStorage, catalog: IndexProfileCatalog, check: MongoStrictCheck) {
  def this(storage: MongoStorage, catalog: IndexProfileCatalog, resolution: MongoSearchStartup.Resolved) =
    this(storage, catalog, MongoStrictCheck.direct(storage, catalog, resolution))

  def seek(after: Option[UUID], limit: Int): List[UUID] = storage.reading { unit =>
    check(unit)
    MongoHeldFillDirectory.page(unit, after, limit)
  }
}

private[mongodb] object MongoHeldFillDirectory {
  private val PageSize = 128
  private val RestorePrefixes = 128
  private given Ordering[UUID] = Keys.textOrder.on(_.toString)

  private def ordered(filter: Bson): Query = Query(filter).sorted(ContentRows.ascending).hinted(ContentRows.ascending)
    .projected(ContentRows.keyAlone)
  private def id(collection: Collection, row: org.bson.BsonDocument): String = Stored(collection.name, row).id

  private def page(unit: ReadUnit, after: Option[UUID], limit: Int): List[UUID] = {
    require(limit > 0 && limit <= PageSize)
    val byId = ordered(after.fold(Filters.empty())(a => Filters.gt("_id", a.toString))).limited(limit)
    def singleKeys(collection: Collection): Vector[UUID] = collection.in(unit).all(byId)
      .map(row => ContentRows.uuid(collection, "_id", id(collection, row)))

    // A row after either single-key page already has limit distinct predecessors in that collection.
    var next = SortedSet.from(singleKeys(Sources.collection) ++ singleKeys(MongoHeldPiecesJournal.collection)).take(limit)
    val restore = MongoHeldRestoreJournal.collection
    val rows = restore.in(unit)
    var prior = after
    var examined = 0
    var finished = false
    while (!finished) {
      val lower = prior.fold(Filters.empty()) { a =>
        // Step over the entire compound-key prefix, not to the next anchor. The first
        // byte after '/' sorts above every key with that separator after this UUID.
        Filters.gte("_id", a.toString + (Keys.Separator.head + 1).toChar)
      }
      // Once the union has a full page, a restore key at or past its last session cannot improve it.
      val window = if (next.size < limit) lower else Filters.and(lower, Filters.lt("_id", next.last.toString + Keys.Separator))
      rows.first(ordered(window)) match {
        case None => finished = true
        case Some(row) =>
          if (examined == RestorePrefixes) throw RetrievalError.unavailable(UnavailableReason.CapacityExceeded)
          examined += 1
          val key = id(restore, row)
          val split = key.indexOf(Keys.Separator)
          if (split < 0) ContentRows.broken(restore, "_id")
          val source = ContentRows.uuid(restore, "_id", key.substring(0, split))
          val current = MongoHeldRestoreJournal.currentKey(source)
          if (!next.contains(source) && (key == current || rows.first(ordered(Filters.eq("_id", current))).nonEmpty))
            next = (next + source).take(limit)
          prior = Some(source)
      }
    }
    next.toList
  }
}
