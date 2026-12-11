package chronicle.storage.mongodb

import chronicle.EmbeddingSpaceChange.Record
import com.mongodb.client.model.Filters
import java.util.UUID
import ponygirls.mongodb.{Doc, Query, ReadUnit, Stored, WriteUnit}

private[mongodb] object ContinuedRuns {
  type Run = (UUID, UUID)
  val collection = Collection("ch_run_continuations", Vector.empty)
  private def key(source: UUID, run: Run): String = Keys.of(Keys.id(source), Keys.id(run._1), Keys.id(run._2))
  private def previous(doc: Stored): Run =
    (StoredKeys.id(collection, "job", doc.text("job")), StoredKeys.id(collection, "run", doc.text("run")))

  def get(unit: ReadUnit, source: UUID, run: Run): Option[Run] =
    collection.in(unit).get(key(source, run)).map(doc => previous(Stored(collection.name, doc)))

  def link(source: UUID, run: Run, donor: Run): JobWrites = JobWrites(1L, collection.entries.toLong, unit =>
    collection.in(unit).insert(Doc("_id" -> Doc.text(key(source, run)), "job" -> Doc.text(donor._1.toString), "run" -> Doc.text(donor._2.toString))))

  def live(unit: ReadUnit): Map[Run, Run] = collection.in(unit).all(Query.all).iterator.map(Stored(collection.name, _)).flatMap { row =>
    val key = StoredKeys.parts(collection, "_id", row.id, 3)
    def id(index: Int): UUID = StoredKeys.id(collection, "_id", key(index))
    Option.when(Sources.get(unit, id(0)).exists(!_.tombstone))((id(1) -> id(2)) -> previous(row))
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

  def append(unit: WriteUnit, changed: Record): Unit = {
    // The writer's fence advances by one; it does not depend on clock resolution or a separate sequence write.
    val order = Keys.of(Keys.text("change"), Keys.number(Math.addExact(unit.head, 1L)))
    collection.in(unit).insert(Doc("_id" -> Doc.text(order), "at" -> Doc.instant(changed.at), "profile" -> Doc.text(changed.profile), "space" -> Doc.text(changed.space),
      "earlierProfiles" -> Doc.int(changed.earlierProfiles), "owners" -> Doc.int(changed.owners), "jobsEnded" -> Doc.int(changed.jobsEnded),
      "jobsQueued" -> Doc.int(changed.jobsQueued), "failuresCarried" -> Doc.int(changed.failuresCarried), "runsContinued" -> Doc.int(changed.runsContinued),
      "chainsDropped" -> Doc.int(changed.chainsDropped)))
  }
  private def read(doc: org.bson.BsonDocument): Record = {
    val row = Stored(collection.name, doc)
    Record(row.instant("at"), row.text("profile"), row.text("space"), row.int("earlierProfiles"), row.int("owners"), row.int("jobsEnded"),
      row.int("jobsQueued"), row.int("failuresCarried"), row.int("runsContinued"), row.int("chainsDropped"))
  }
  def latest(unit: ReadUnit): Option[Record] = collection.in(unit).first(Query.all.sorted(Newest)).map(read)
  def all(unit: ReadUnit): List[Record] = collection.in(unit).all(Query.all.sorted(StoredKeys.ascending)).map(read).toList
}
