package chronicle.storage.mongodb

import chronicle.{Check, EmbeddingSpaceChange}
import chronicle.EmbeddingSpaceChange.Record
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}

private[mongodb] object ContinuedRuns {
  type Run = (UUID, UUID)
  val collection = Collection("ch_run_continuations", Vector.empty)
  private def key(source: UUID, run: Run): String = Keys.of(Keys.id(source), Keys.id(run._1), Keys.id(run._2))
  final case class Edge(source: UUID, run: Run, donor: Run)
  private def coordinate(row: Stored): (UUID, Run) = {
    val key = StoredKeys.parts(collection, "_id", row.id, 3)
    def id(index: Int): UUID = StoredKeys.id(collection, "_id", key(index))
    id(0) -> (id(1) -> id(2))
  }
  private def previous(doc: Stored): Run =
    (StoredKeys.id(collection, "job", doc.text("job")), StoredKeys.id(collection, "run", doc.text("run")))

  def document(source: UUID, run: Run, donor: Run): BsonDocument =
    Doc("_id" -> Doc.text(key(source, run)), "job" -> Doc.text(donor._1.toString), "run" -> Doc.text(donor._2.toString))

  /** The native edge, independent of the current jobs or the serving visibility of its source. */
  def decode(document: BsonDocument): Edge = {
    val row = Stored(collection.name, document)
    val (source, run) = coordinate(row)
    Edge(source, run, previous(row))
  }

  def get(unit: ReadUnit, source: UUID, run: Run): Option[Run] =
    collection.in(unit).get(key(source, run)).map(decode(_).donor)

  def link(source: UUID, run: Run, donor: Run): JobWrites = JobWrites(1L, collection.entries.toLong, unit =>
    collection.in(unit).insert(document(source, run, donor)))

  def live(unit: ReadUnit): Map[Run, Run] = collection.in(unit).all(Query.all).iterator.map(Stored(collection.name, _)).flatMap { row =>
    val (source, run) = coordinate(row)
    Option.when(Sources.get(unit, source).exists(!_.tombstone))(run -> previous(row))
  }.toMap

  def eraseSource(unit: WriteUnit, source: UUID, rows: Int, limits: UnitBounds): Boolean = {
    val room = math.min(rows, math.min(limits.documents, limits.indexEntries / collection.entries))
    val keys = collection.in(unit).all(Query(Keys.under(Keys.id(source))).sorted(StoredKeys.ascending).projected(ContentRows.only("_id")).limited(room))
      .map(row => Stored(collection.name, row).id)
    if (keys.nonEmpty) {
      limits.admit(keys.size, keys.size.toLong * collection.entries)
      collection.in(unit).deleteAll(Filters.in("_id", keys*))
    }
    keys.nonEmpty
  }
}

private[mongodb] object SpaceChanges {
  val collection = Collection("ch_embedding_space_changes", Vector.empty)
  private val Newest = Doc("_id" -> Doc.int(-1))

  def key(id: Long): String = Keys.of(Keys.text("change"), Keys.number(id))

  private def id(document: BsonDocument): Long = decodeKey(Stored(collection.name, document).id)

  def decodeKey(key: String): Long = {
    val parts = StoredKeys.parts(collection, "_id", key, 2)
    if (parts(0) != "change") StoredKeys.broken(collection, "_id")
    val value = StoredKeys.long(collection, "_id", parts(1))
    if (value == 0L) StoredKeys.broken(collection, "_id")
    value
  }

  /** No sequence write: reuse the existing ordered key. A transferred history may be ahead of the write head.
    * Read its highest key in this transaction, and leave the entire retarget uncommitted on exhaustion. */
  def append(unit: WriteUnit, changed: Record): Unit = {
    val highest = collection.in(unit).first(Query.all.sorted(Newest).projected(ContentRows.only("_id"))).fold(0L)(id)
    val prior = math.max(unit.head, highest)
    Check(prior < Long.MaxValue, "internal", "embedding space change order exhausted")
    insert(unit, prior + 1L, changed)
  }

  def document(id: Long, changed: Record): BsonDocument = {
    Check(id > 0L, "internal", "invalid embedding space change order")
    Doc("_id" -> Doc.text(key(id)), "at" -> Doc.instant(changed.at), "profile" -> Doc.text(changed.profile), "space" -> Doc.text(changed.space),
      "earlierProfiles" -> Doc.int(changed.earlierProfiles), "owners" -> Doc.int(changed.owners), "jobsEnded" -> Doc.int(changed.jobsEnded),
      "jobsQueued" -> Doc.int(changed.jobsQueued), "failuresCarried" -> Doc.int(changed.failuresCarried), "runsContinued" -> Doc.int(changed.runsContinued),
      "chainsDropped" -> Doc.int(changed.chainsDropped))
  }
  def insert(unit: WriteUnit, id: Long, changed: Record): Unit = collection.in(unit).insert(document(id, changed))

  def decode(doc: BsonDocument): (Long, Record) = {
    val row = Stored(collection.name, doc)
    id(doc) -> EmbeddingSpaceChange.Record(row.instant("at"), row.text("profile"), row.text("space"), row.int("earlierProfiles"), row.int("owners"), row.int("jobsEnded"),
      row.int("jobsQueued"), row.int("failuresCarried"), row.int("runsContinued"), row.int("chainsDropped"))
  }
  def latest(unit: ReadUnit): Option[Record] = collection.in(unit).first(Query.all.sorted(Newest)).map(decode(_)._2)
  def all(unit: ReadUnit): List[Record] = collection.in(unit).all(Query.all.sorted(StoredKeys.ascending)).map(decode(_)._2).toList
}
