package chronicle.storage.mongodb

import chronicle.{IndexingStage, StorageFailure, StorageFailureClass}
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, MongoFailure, Query, ReadUnit, Stored, WriteUnit}

/** How the keys of the ledger, of the windows, of accepted work and of the values are read back, each component as
  * [[Keys]] wrote it. A stored key that this storage did not write so is the store's `stored-row`, never a default. */
private[mongodb] object StoredKeys {
  def broken(collection: Collection, field: String): Nothing = throw MongoFailure.stored(collection.name, field)
  /** The components of `key`, a key of `count` components that the field `field` holds. */
  def parts(collection: Collection, field: String, key: String, count: Int): Array[String] = {
    val found = key.split(Keys.Separator, -1)
    if (found.length == count) found else broken(collection, field)
  }
  /** A UUID in its canonical form, as a key and a field hold an id. */
  def id(collection: Collection, field: String, text: String): UUID =
    try { val id = UUID.fromString(text); if (id.toString == text) id else broken(collection, field) } catch { case _: IllegalArgumentException => broken(collection, field) }
  private def number(collection: Collection, field: String, part: String, digits: Int): Long =
    if (part.length == digits && part.forall(digit => digit >= '0' && digit <= '9')) part.toLongOption.getOrElse(broken(collection, field)) else broken(collection, field)
  /** A component that `Keys.number` wrote of an `Int`. */
  def int(collection: Collection, field: String, part: String): Int = { val value = number(collection, field, part, IntDigits); if (value <= Int.MaxValue) value.toInt else broken(collection, field) }
  /** A component that `Keys.number` wrote of a `Long`. */
  def long(collection: Collection, field: String, part: String): Long = number(collection, field, part, LongDigits)
  /** A component that holds a stage by its name. */
  def stage(collection: Collection, field: String, part: String): IndexingStage = IndexingStage.values.find(_.toString == part).getOrElse(broken(collection, field))
  private val IntDigits = Keys.number(0).toString.length
  private val LongDigits = Keys.number(0L).toString.length
  /** The order of the keys. */
  val ascending: Bson = Doc("_id" -> Doc.int(1))
}

/** The values that a job's accepted work and its kept partial answers hold (`ch_values`). A value is a text, the
  * compact form of a JSON value, as both other stores keep it; it is cut into chunks, a document each, under the key
  * of the document that names the value, with the kind of that document after the job, and the chunk's number:
  *
  * | The value of | Named by | `_id` of its chunk `n` |
  * |---|---|---|
  * | accepted work | the checkpoint `<job>/<run>/<stage>/<window>/<part>` ([[Work]]) | `<job>/work/<run>/<stage>/<window>/<part>/<n>` |
  * | a window's kept parts | the window `<job>/<run>/<budget epoch>/<window>` ([[Windows]]) | `<job>/kept/<run>/<budget epoch>/<window>/<n>` |
  *
  * `text` (text) is the chunk. A value's chunks are the documents of one range of keys, in the order of their
  * numbers, from 0; the values of the parts of a window, and those that are kept for the windows of a job, are a
  * range each. No index beside the key's.
  *
  * '''Nothing is staged.''' The chunks of a value are written by the unit that writes the document which names it,
  * and deleted by the unit that removes or replaces that document: a chunk exists exactly while its name does. A
  * reader finds a value through its name alone, which says how many chunks it has, and holds it to the hash that the
  * name states. A chunk never changes.
  *
  * '''Bounds.''' A chunk holds at most [[CheckpointLimits.chunkChars]] UTF-16 units and ends inside no character:
  * three bytes a unit at the most, so a chunk's document stays below the 8 MiB that a chunk may measure. A value of
  * more than [[CheckpointLimits.valueChunks]] chunks is refused before its unit ([[admitted]]). */
private[mongodb] object Values {
  val collection: Collection = Collection("ch_values", Vector.empty)
  private val Text = "text"
  private val OfWork = Keys.text("work")
  private val OfWindows = Keys.text("kept")
  /** The state of the storage's refusal of a value of more chunks than a value may have. */
  val State = "value-chunks"

  /** Where a value is kept: the components that the keys of its chunks begin with. */
  final class Place private[Values] (job: Keys.Part, kind: Keys.Part, more: Seq[Keys.Part]) {
    /** The key of the value's chunk `number`. */
    def key(number: Int): String = Keys.of(job, kind, (more :+ Keys.number(number))*)
    /** Every chunk of the value. */
    val all: Bson = Keys.under(job, (kind +: more)*)
  }
  /** The place of the value of the checkpoint at `at`. */
  def ofWork(at: Coordinates): Place = new Place(Keys.id(at.job), OfWork, Seq(Keys.id(at.run), Keys.text(at.stage.toString), Keys.number(at.window), Keys.number(at.part)))
  /** The place of the kept parts of a window of a run in a budget epoch. */
  def ofWindow(job: UUID, run: UUID, epoch: Long, window: Int): Place = new Place(Keys.id(job), OfWindows, Seq(Keys.id(run), Keys.number(epoch), Keys.number(window)))
  /** The chunks of the values of every part of one window and stage of a run. */
  def ofParts(job: UUID, run: UUID, stage: IndexingStage, window: Int): Bson = Keys.under(Keys.id(job), OfWork, Keys.id(run), Keys.text(stage.toString), Keys.number(window))
  /** The chunks of the kept parts of every window of a job, of every run and budget epoch. */
  def keptOf(job: UUID): Bson = Keys.under(Keys.id(job), OfWindows)
  /** Every chunk that the store keeps for a job, of its accepted work and of its windows. */
  def ofJob(job: UUID): Bson = Keys.under(Keys.id(job))

  /** `text` cut into chunks of at most `chunkChars` UTF-16 units, none of which ends inside a character. */
  def cut(text: String, chunkChars: Int): Vector[String] = {
    require(chunkChars >= CheckpointLimits.LeastChunkChars, "a chunk holds a character whole")
    val chunks = Vector.newBuilder[String]
    var from = 0
    while (from < text.length) {
      var until = math.min(text.length, from + chunkChars)
      if (until < text.length && Character.isLowSurrogate(text.charAt(until)) && Character.isHighSurrogate(text.charAt(until - 1))) until -= 1
      chunks += text.substring(from, until)
      from = until
    }
    chunks.result()
  }
  /** `text` as the chunks of a value that a unit may write under `limits`. A text of more chunks than a value may
    * have is refused: a storage failure of the class `UnitTooLarge` (state [[State]]). It is called before the unit
    * that would write the value, so nothing of that unit exists; the same value given again is refused again. */
  def admitted(text: String, limits: CheckpointLimits): Vector[String] = {
    val chunks = cut(text, limits.chunkChars)
    if (chunks.size > limits.valueChunks) throw StorageFailure(StorageFailureClass.UnitTooLarge, Some(State), new IllegalStateException(
      s"a value of ${text.length} UTF-16 units is ${chunks.size} chunks of ${limits.chunkChars}, and one unit of this store writes a value of at most ${limits.valueChunks} chunks"))
    chunks
  }

  def document(place: Place, number: Int, text: String): BsonDocument = Doc("_id" -> Doc.text(place.key(number)), Text -> Doc.text(text))

  /** A native chunk's owner, independently of any parent selecting a range of chunks. */
  enum Owner {
    case Work(at: Coordinates)
    case Window(job: UUID, run: UUID, epoch: Long, window: Int)
  }
  def owner(key: String): (Owner, Int) = {
    val field = "_id"
    val parts = key.split(Keys.Separator, -1)
    def id(index: Int): UUID = StoredKeys.id(collection, field, parts(index))
    def int(index: Int): Int = StoredKeys.int(collection, field, parts(index))
    parts.lift(1) match {
      case Some("work") if parts.length == 7 =>
        Owner.Work(Coordinates(id(0), id(2), StoredKeys.stage(collection, field, parts(3)), int(4), int(5))) -> int(6)
      case Some("kept") if parts.length == 6 =>
        Owner.Window(id(0), id(2), StoredKeys.long(collection, field, parts(3)), int(4)) -> int(5)
      case _ => StoredKeys.broken(collection, field)
    }
  }

  /** What writing `chunks` as the value at `place` holds: a document and an index entry a chunk. The place holds no
    * chunk in the unit's state, or the unit removes those it holds first. */
  def writing(place: Place, chunks: Vector[String]): JobWrites = JobWrites(chunks.size.toLong, chunks.size.toLong,
    unit => collection.in(unit).insertAll(chunks.zipWithIndex.map((chunk, number) => document(place, number, chunk))))
  /** What removing the value of `chunks` chunks at `place` holds: its documents, each an index entry. */
  def removing(place: Place, chunks: Int): JobWrites = if (chunks == 0) JobWrites.none else JobWrites(chunks.toLong, chunks.toLong, unit => { collection.in(unit).deleteAll(place.all); () })
  /** The value of `chunks` chunks at `place`, a place that a document of the unit's state names. Chunks that are not
    * all there, or are not the chunks from 0 on, are a broken invariant of the store: `stored-row`. */
  def read(unit: ReadUnit, place: Place, chunks: Int): String = reading(unit, place, chunks, nonempty = false)
  /** Transfer census uses the same reconstruction, and rejects an empty extra chunk even if the owner was
    * edited to count it. Ordinary product chunks are always nonempty. */
  def transferText(unit: ReadUnit, place: Place, chunks: Int): String = reading(unit, place, chunks, nonempty = true)
  private def reading(unit: ReadUnit, place: Place, chunks: Int, nonempty: Boolean): String = {
    val text = new StringBuilder
    var next = 0
    collection.in(unit).foreach(Query(place.all).sorted(StoredKeys.ascending)) { document =>
      val stored = Stored(collection.name, document)
      if (stored.id != place.key(next)) StoredKeys.broken(collection, "_id")
      val value = stored.text(Text)
      if (nonempty && value.isEmpty) StoredKeys.broken(collection, Text)
      text.append(value)
      next += 1
    }
    if (next != chunks) StoredKeys.broken(collection, "_id")
    text.result()
  }
}
