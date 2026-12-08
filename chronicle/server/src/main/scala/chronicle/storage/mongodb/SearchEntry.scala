package chronicle.storage.mongodb

import chronicle.SearchWords
import chronicle.api.{Chunk, ContentView}
import java.util.UUID
import org.bson.BsonValue
import ponygirls.mongodb.{Doc, Index, MongoFailure, Stored}

/** What the search index keeps of a piece's chunk: the fields of the piece's document of `words` that come from the
  * chunk. That document stands under the piece's key (`_id`: `<generation>/<ordinal>`) and holds beside these fields
  * the piece's `owner` and `source` (texts), and `gen` (text) and `ord` (int), the generation that wrote the piece
  * and the piece's ordinal. The unit that writes a piece writes its entry with it ([[fields]]) and counts what the
  * entry adds to the unit ([[entries]]).
  *
  * The lexical rule is `chronicle.SearchWords`: a piece matches a text when it holds every word of the text, and its
  * score is the number of the words of its document that are words of the text, which is the sum of the counts of the
  * text's words.
  *
  * @param id the chunk's id, which the references of a page name before a chunk is fetched
  * @param counted the words of the piece's document (`SearchWords.document`: its text, its summary and its tags), each
  *                once and in the order in which they first stand, each with the number of times it stands there */
private[mongodb] final case class SearchEntry(id: UUID, counted: Vector[(String, Int)]) {
  def words: Vector[String] = counted.map(_._1)
  /** The entry's fields of the document: `w`, the words, an array of texts; `c`, a document that holds each word's
    * count, an int, under the word (a word is letters and digits, so it is the name of a field; a statement reads it
    * with `$getField` and never as a path); `id`, the chunk's id as text. */
  def fields: List[(String, BsonValue)] = List(
    SearchEntry.Words -> Doc.texts(words),
    SearchEntry.Counts -> Doc(counted.map((word, count) => word -> Doc.int(count))*),
    SearchEntry.Id -> Doc.text(id.toString))
  /** The index entries that the entry's document adds to the unit that writes it (`UnitBounds`): its `_id`, and of
    * [[SearchEntry.owned]] one for each word, or one where the piece has no word. The piece's other documents add
    * their own (`Collection.entries`).
    *
    * A piece of the largest size the profile admits adds 1 708: its document has at most 1 707 words that differ. A
    * fragment of `Fragments.maxBytes` bytes holds 695 (the 36 words of one byte, then words of two bytes, with a byte
    * between two words), a summary of `ProblemPassages.summaryScalars` scalars 500, and each of
    * `ProblemPassages.maximumTags` tags of `tagScalars` scalars 32. The fold adds none: the one code point whose fold
    * is two code points, U+0130, folds to a letter and a mark that separates words, a word's end in the bytes that a
    * letter and a separator take. So a unit in production, of 100 000 index entries, takes 58 such pieces with their
    * other documents. */
  def entries: Int = 1 + math.max(1, counted.size)
}
private[mongodb] object SearchEntry {
  val Words = "w"
  val Counts = "c"
  val Id = "id"
  /** The fields of a `words` document that say whose piece it is. */
  val Owner = "owner"
  val Source = "source"
  val Generation = "gen"
  val Ordinal = "ord"
  /** The index of `words` that a lexical read goes by: an owner's entries that hold a word. It is over the array `w`,
    * so a document has an entry of it for each of its words, and it is the one index that holds a word: a second one
    * over `w` would double what a part of a publication writes. No index holds `c` or `id`. */
  val owned: Index = Index("owned", Doc(Owner -> Doc.int(1), Words -> Doc.int(1)), unique = false)
  def of(chunk: Chunk): SearchEntry = {
    val words = SearchWords.of(SearchWords.document(chunk))
    val counts = words.groupMapReduce(identity)(_ => 1)(_ + _)
    SearchEntry(chunk.id, words.distinct.map(word => word -> counts(word)))
  }
  /** The id that a field of a stored document holds as text: a UUID in its canonical form, and `stored-row` for any
    * other text. */
  def uuid(collection: String, field: String, text: String): UUID =
    try { val id = UUID.fromString(text); if (id.toString == text) id else throw MongoFailure.stored(collection, field) }
    catch { case _: IllegalArgumentException => throw MongoFailure.stored(collection, field) }
}

/** What a hit shows of its session's publication, as the session's scope document holds it.
  *
  * The scope document of a published source (`published`) stands under the source's id and is written whole by the
  * switch that publishes a generation of the source; `current` and `retired` follow the generation's own document in
  * the unit that changes it. A search asks of it, in its statements:
  *
  *  - `owner` (text): the source's owner;
  *  - `generation` (text) and `revision` (int): the published view;
  *  - `profile` (text): the profile that the generation was published under;
  *  - `current` and `retired` (flags): whether the generation is in a format that this release's readers answer, and
  *    whether an explicit rebuild retired it;
  *  - `described` (long): what the stored members of the published revision's description cost a read;
  *  - `start` (long or null): the microsecond of the published revision's start (`SearchPolicy.microsecond`); null for
  *    a revision without a start and for a stored start that the rule does not place;
  *  - `project` and `branch` (text or null): the published revision's;
  *  - `runs` (an array of documents `g`, `lo`, `hi`): the pieces that the generation holds, each run the ordinals
  *    from `lo` to below `hi` of the pieces that the generation `g` wrote. No run is empty, so a generation without a
  *    piece has none, and a search entry is a piece of what is published exactly when a run of its source's document
  *    holds its `gen` and its `ord`;
  *  - `generated` and `metadata` (arrays of texts): the session's tags, each once in the two together: the tags of the
  *    generation's pieces, and the tags of the published revision's metadata that are not among those;
  *  - `folds` (an array of texts): `TextFold.fold` of each tag, in the order of `generated` and then `metadata`.
  *
  * @param described what the stored members of the published revision's description cost a read */
private[mongodb] final case class SearchPublication(source: UUID, generation: UUID, revision: Int, current: Boolean, retired: Boolean, described: Long) {
  def view: ContentView = ContentView(revision, Some(generation))
}
private[mongodb] object SearchPublication {
  val Owner = "owner"
  val Generation = "generation"
  val Revision = "revision"
  val Profile = "profile"
  val Current = "current"
  val Retired = "retired"
  val Described = "described"
  val Start = "start"
  val Project = "project"
  val Branch = "branch"
  val Runs = "runs"
  val RunGeneration = "g"
  val RunFrom = "lo"
  val RunUntil = "hi"
  val Generated = "generated"
  val Metadata = "metadata"
  val Folds = "folds"
  /** What a statement that answers a hit's publication projects of the scope document. */
  val shown: List[String] = List(Generation, Revision, Current, Retired, Described)
  /** The publication of a scope document, or of a document that holds the fields [[shown]] of one under the source's
    * id: `stored-row` for one that does not. */
  def of(stored: Stored): SearchPublication = SearchPublication(SearchEntry.uuid(stored.collection, "_id", stored.id),
    SearchEntry.uuid(stored.collection, Generation, stored.text(Generation)), stored.int(Revision), stored.flag(Current), stored.flag(Retired), stored.long(Described))
}
