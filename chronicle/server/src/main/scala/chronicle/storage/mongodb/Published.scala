package chronicle.storage.mongodb

import chronicle.{Claim, DomainError, ProblemRows, SearchPolicy, TextFold, TextOrder, Wire}
import com.mongodb.client.model.Filters
import java.util.UUID
import org.bson.BsonDocument
import org.bson.conversions.Bson
import ponygirls.mongodb.{Doc, Index, Query, ReadUnit, Stored, WriteUnit}
import scala.jdk.CollectionConverters.*

/** What makes a piece searchable: two documents under the piece's key, `<generation>/<ordinal>`, in collections of
  * their own, written by the unit that writes the piece and removed by a retirement while the piece stays.
  *
  *  - `ch_words`: `owner`, `source` and `gen` text, `ord` int (whose piece it is: its source with the source's owner,
  *    the generation that wrote it and its ordinal), and what the search index keeps of the piece's chunk
  *    ([[SearchEntry]]): `w`, `c` and `id`. Its index is [[SearchEntry.owned]] (`owner`, `w`), over the array of the
  *    words: a document has an entry of it for each word.
  *  - `ch_vectors`: `owner`, `source`, `gen`, `ord`, and `v`, the piece's vector in single precision as the server's
  *    vector expressions read it (`Doc.vector`). No index beside the key's: the vectors of a run of a generation are a
  *    range of keys. About 4.2 KiB at 1 024 dimensions.
  *
  * '''What a search may select.''' An entry is a piece of what is published exactly when the scope document of its
  * source ([[Published]]) has a run with the entry's `gen` and its `ord`. Nothing else decides it: an entry of a
  * staged generation, of a replaced lineage or of a piece that a version wrote again is in no run, whether or not a
  * retirement has removed it yet. */
private[mongodb] object SearchDocs {
  val words: Collection = Collection("ch_words", Vector(SearchEntry.owned))
  val vectors: Collection = Collection("ch_vectors", Vector.empty)
  /** The field of a document of `ch_vectors` that holds the piece's vector. */
  val Embedding = "v"
  val Rank = "rank"
  val HasVector = "hasVector"
  private def owned(key: String, owner: String, source: UUID, generation: UUID, ordinal: Int): List[(String, org.bson.BsonValue)] = List("_id" -> Doc.text(key), SearchEntry.Owner -> Doc.text(owner),
    SearchEntry.Source -> Doc.text(source.toString), SearchEntry.Generation -> Doc.text(generation.toString), SearchEntry.Ordinal -> Doc.int(ordinal))
  /** The document of `ch_words` of the piece at `ordinal` of `generation`, a generation of `source`, whose owner is
    * `owner`. */
  def word(owner: String, source: UUID, generation: UUID, ordinal: Int, entry: SearchEntry): BsonDocument =
    Doc((owned(PieceDocs.key(generation, ordinal), owner, source, generation, ordinal) ++ entry.fields)*)
  /** The document of `ch_vectors` of the same piece: the vector as it was embedded, each number in single
    * precision. */
  def vector(owner: String, source: UUID, generation: UUID, ordinal: Int, values: Seq[Double]): BsonDocument =
    Doc((owned(PieceDocs.key(generation, ordinal), owner, source, generation, ordinal) :+ (Embedding -> Doc.vector(values.iterator.map(_.toFloat).toArray)))*)
  /** The index entries of a document of `ch_words` that holds `words` words, as it is stored: its key, and of the
    * index of the words one for each word, or one where it has none. What `SearchEntry.entries` counts of the
    * document before it is written. */
  def wordEntries(words: Int): Int = 1 + math.max(1, words)
  val vectorFields: Bson = ContentRows.only(Embedding, Rank)
  /** The vector of a document that holds [[vectorFields]]. */
  def vector(stored: Stored): Seq[Double] = PieceDocs.readVector(stored, Embedding).iterator.map(_.toDouble).toVector

  import chronicle.storage.transfer.{Refusal, TransferFailure}
  import chronicle.storage.transfer.Manifest.*
  import org.bson.BsonValue

  def floats(bits: VectorBits, width: Int, key: Key): Option[Array[Float]] = bits match {
    case VectorBits.Absent => None
    case VectorBits.Present(n, words) =>
      requireEvidence(n == width && words.size == width, Refusal.InvalidRecord, key)
      val values = words.iterator.map(java.lang.Float.intBitsToFloat).toArray
      requireEvidence(values.forall(java.lang.Float.isFinite), Refusal.InvalidRecord, key)
      Some(values)
  }
  def bits(values: Option[Array[Float]], width: Int, key: Key): VectorBits = values.fold[VectorBits](VectorBits.Absent) { array =>
    requireEvidence(array.length == width && array.forall(java.lang.Float.isFinite), Refusal.InvalidRecord, key)
    VectorBits.Present(width, array.iterator.map(java.lang.Float.floatToRawIntBits).toVector)
  }
  private def requireEvidence(ok: Boolean, code: Refusal, key: Key): Unit =
    if (!ok) throw TransferFailure(code, Some(key.kind), Some(rangeOf(key)))

  private def rankField(rank: Option[Int]): BsonValue = Doc.optional(rank)(Doc.int)
  def legacyWord(owner: String, source: UUID, id: PieceId, entry: SearchEntry, rank: Option[Int], vector: Boolean): BsonDocument =
    word(owner, source, id.origin, id.ordinal, entry).append(Rank, rankField(rank)).append(HasVector, Doc.flag(vector))
  def legacyVector(owner: String, source: UUID, id: PieceId, values: Array[Float], rank: Option[Int]): BsonDocument =
    Doc((owned(PieceDocs.key(id.origin, id.ordinal), owner, source, id.origin, id.ordinal) ++
      List(Embedding -> Doc.vector(values), Rank -> rankField(rank), SearchEntry.Id -> Doc.text(id.id.toString)))*)

  def posting(owner: String, source: UUID, id: PieceId, entry: SearchEntry): PostingEvidence =
    PostingEvidence.fromWords(owner, source, IndexSubject.Publication(id.origin), id.id.toString,
      entry.counted.map((term, count) => CountedWord(term, count.toLong)))

  /** The portable digest is over the actual stored rows. There is no digest or word list copied from the wire. */
  def evidence(owner: String, source: UUID, id: PieceId, width: Int, word: Option[Stored], vector: Option[Stored]): Option[LegacySearch] = {
    val key = Key(Kind.Piece, Vector(Part.Id(id.origin), Part.Num(id.ordinal), Part.Id(id.id)))
    def check(ok: Boolean): Unit = requireEvidence(ok, Refusal.InvalidPosting, key)
    def owns(row: Stored): Unit = check(row.id == PieceDocs.key(id.origin, id.ordinal) && row.text(SearchEntry.Owner) == owner &&
      row.text(SearchEntry.Source) == source.toString && row.text(SearchEntry.Generation) == id.origin.toString && row.int(SearchEntry.Ordinal) == id.ordinal)
    def rank(row: Stored): Option[Int] = if (row.document.containsKey(Rank)) row.intOption(Rank) else Some(row.int(SearchEntry.Ordinal))
    check(word.nonEmpty || vector.isEmpty)
    word.map { row =>
      owns(row)
      check(row.text(SearchEntry.Id) == id.id.toString)
      val explicit = row.document.containsKey(Rank)
      check(explicit == row.document.containsKey(HasVector) && vector.nonEmpty == (!explicit || row.flag(HasVector)))
      val ordinal = rank(row)
      val embedding = vector.map { v =>
        owns(v)
        check(v.document.containsKey(Rank) == explicit && rank(v) == ordinal)
        if (explicit) check(v.text(SearchEntry.Id) == id.id.toString)
        PieceDocs.readVector(v, Embedding)
      }
      val terms = row.texts(SearchEntry.Words)
      val counts = row.nested(SearchEntry.Counts)
      check(terms.distinct.size == terms.size && terms.size == counts.document.size && terms.forall(term => term.nonEmpty && counts.document.containsKey(term)))
      val actual = terms.map(term => CountedWord(term, counts.int(term).toLong))
      check(actual.forall(_.count > 0))
      LegacySearch(ordinal, bits(embedding, width, key), PostingEvidence.fromWords(row.text(SearchEntry.Owner),
        UUID.fromString(row.text(SearchEntry.Source)), IndexSubject.Publication(UUID.fromString(row.text(SearchEntry.Generation))), row.text(SearchEntry.Id), actual))
    }
  }
}

/** What a unit writes of one piece: the piece's document, the two that make it searchable, and what the three add
  * to the unit, [[PieceWrite.Documents]] documents and `indexEntries` index entries (the key of each, and of the
  * words' document one for each word that differs: `SearchEntry.entries`). A piece of the largest size that the
  * profile admits adds 1 710 entries. */
private[mongodb] final case class PieceWrite(ordinal: Int, tags: List[String], piece: BsonDocument, words: BsonDocument, vector: BsonDocument, indexEntries: Int)
    extends PieceWrite.Plan {
  def wordDocument: Option[BsonDocument] = Some(words)
  def vectorDocument: Option[BsonDocument] = Some(vector)
}
private[mongodb] object PieceWrite {
  import chronicle.storage.transfer.{Refusal, TransferFailure}
  import chronicle.storage.transfer.Manifest.*

  sealed trait Plan {
    def piece: BsonDocument
    def wordDocument: Option[BsonDocument]
    def vectorDocument: Option[BsonDocument]
    def indexEntries: Int
    def documents: Int = 1 + wordDocument.size + vectorDocument.size
    def bsonBytes: Long = ContentRows.size(piece) + wordDocument.iterator.map(ContentRows.size).sum + vectorDocument.iterator.map(ContentRows.size).sum
    def largestDocument: Long = (Iterator.single(piece) ++ wordDocument.iterator ++ vectorDocument.iterator).map(ContentRows.size).max
  }
  final class Checked private[PieceWrite](val piece: BsonDocument, val wordDocument: Option[BsonDocument], val vectorDocument: Option[BsonDocument], val indexEntries: Int)
      extends Plan

  val Documents = 3
  def of(owner: String, source: UUID, generation: UUID, piece: ProblemRows.Piece): PieceWrite = {
    val entry = SearchEntry.of(piece.chunk)
    PieceWrite(piece.ordinal, piece.chunk.tags, PieceDocs.document(generation, piece), SearchDocs.word(owner, source, generation, piece.ordinal, entry),
      // This store keeps a vector for each piece: a piece comes with one, accepted or its parent's.
      SearchDocs.vector(owner, source, generation, piece.ordinal, piece.vector.getOrElse(throw DomainError("internal", "a piece without its vector"))),
      PieceDocs.collection.entries + entry.entries + SearchDocs.vectors.entries)
  }
  /** The caller resolves the message position against this generation's bound revision and supplies its
    * registered space's width (not the width of today's deployment). Blocks must have been closed first. */
  def checked(owner: String, generation: StoredGeneration, width: Int, record: Record.Piece, payload: io.circe.Json,
    link: Option[Record.PieceLink], messagePosition: Int): Checked = {
    val key = chronicle.storage.transfer.Manifest.key(record)
    def demand(ok: Boolean, code: Refusal): Unit = if (!ok) throw TransferFailure(code, Some(key.kind), Some(rangeOf(key)))
    val id = record.id
    demand(generation.id == id.origin && generation.published && !generation.retired && id.ordinal >= 0 && messagePosition >= 0 &&
      width > 0 && width <= ponygirls.retrieval.Vectors.maxDimensions, Refusal.InvalidRecord)
    demand(PieceDocs.physicalOwns(generation, id.ordinal), Refusal.InvalidDensity)
    demand(link.forall(l => l.origin == id.origin && l.id == id.id && l.position == id.ordinal && l.passageOrdinal >= 0) &&
      (link.nonEmpty || !generation.current), Refusal.MissingLink)
    val chunk = chronicle.api.Chunk.codecJson.decode(chronicle.Wire.ctx, payload).toOption.getOrElse(throw TransferFailure(Refusal.InvalidRecord, Some(key.kind), Some(rangeOf(key))))
    demand(chunk.id == id.id && chunk.sessionId == generation.source && chunk.spans.size == 1 && java.lang.Double.isFinite(chunk.score), Refusal.InvalidRecord)
    demand(chunk.spans.forall(PieceDocs.validSpan), Refusal.InvalidBytes)
    val encoded = chronicle.Wire.encode(chronicle.api.Chunk.codecJson, chunk)
    demand(encoded == payload, Refusal.InvalidRecord)
    val normalized = encoded.noSpaces
    try chronicle.PostgresTransferFrozenBudget.preflight(key.kind, normalized, window = false)
    catch { case r: TransferFailure if r.range.isEmpty => throw TransferFailure(r.code, Some(key.kind), Some(rangeOf(key))) }
    val bytes = canonicalJson(encoded)
    record.payload match {
      case Value.SemanticJson(expected) => demand(bytes.size <= BlockBytes && expected == encoded, Refusal.InvalidBytes)
      case Value.Blocked(ValueForm.SemanticJson, ref) => demand(bytes.size > BlockBytes && bytes.size.toLong == ref.length && Digest.hash(bytes) == ref.sha256, Refusal.InvalidBytes)
      case _ => demand(false, Refusal.InvalidBytes)
    }
    val archive = SearchDocs.floats(record.vector, width, key)
    val legacy = record.legacySearch.map { evidence =>
      val terms = SearchEntry.of(chunk)
      demand(SearchDocs.posting(owner, generation.source, id, terms) == evidence.postings, Refusal.InvalidPosting)
      val vector = SearchDocs.floats(evidence.vector, width, key)
      (SearchDocs.legacyWord(owner, generation.source, id, terms, evidence.rank, vector.nonEmpty),
        vector.map(SearchDocs.legacyVector(owner, generation.source, id, _, evidence.rank)), terms.entries)
    }
    val doc = PieceDocs.document(id, chunk, link.map(_.passageOrdinal), messagePosition, archive)
    val result = new Checked(doc, legacy.map(_._1), legacy.flatMap(_._2), PieceDocs.collection.entries + legacy.fold(0)(_._3) +
      legacy.flatMap(_._2).size * SearchDocs.vectors.entries)
    demand(result.largestDocument <= ponygirls.mongodb.MongoStore.DocumentBytes && result.bsonBytes <= Bounds.Production.bytes &&
      result.indexEntries <= ponygirls.mongodb.MongoStore.UnitIndexEntries, Refusal.Limit)
    result
  }

  /** The documents of `pieces`, inserted: one statement per nonempty collection. */
  def insert(unit: WriteUnit, pieces: Seq[Plan]): Unit = {
    PieceDocs.collection.in(unit).insertAll(pieces.map(_.piece))
    SearchDocs.words.in(unit).insertAll(pieces.flatMap(_.wordDocument))
    SearchDocs.vectors.in(unit).insertAll(pieces.flatMap(_.vectorDocument))
  }
}

/** The two collections that count the pieces with a tag, a document each under `<of>/<SHA-256 of the tag>` (a tag is
  * any text, and a key is bounded) with the tag in `tag`:
  *
  *  - [[TagCounts.deltas]] (`ch_tag_deltas`), under a staged generation: `d` long, the generation's change of its
  *    lineage's count of pieces with the tag. A part of pieces adds the tags of the pieces it writes and, for a later
  *    version of a lineage, takes the tags of the parent's pieces at their ordinals. A change of 0 is no document.
  *  - [[TagCounts.counts]] (`ch_tag_counts`), under a lineage: `n` long, the pieces of the lineage's latest version
  *    that carry the tag. A switch folds its generation's changes into them; a count of 0 is no document.
  *
  * A piece counts once for a tag, however often it names it. No index beside the keys'; about half a KiB a document. */
private[mongodb] object TagCounts {
  private val Tag = "tag"
  /** The keys that one statement names. */
  private val KeysAsked = 1000
  def digest(tag: String): String = Wire.hash(tag)
  /** How many pieces carry each tag. */
  def counted(pieces: Iterable[List[String]]): Map[String, Long] = pieces.iterator.flatMap(_.distinct).toVector.groupMapReduce(identity)(_ => 1L)(_ + _)
  /** The change of the counts that adding the pieces of `added` and taking those of `taken` makes, each piece given
    * as its tags: for each tag whose count changes, by how much. */
  def change(added: Iterable[List[String]], taken: Iterable[List[String]]): Map[String, Long] =
    (counted(added).toVector ++ counted(taken).toVector.map((tag, count) => tag -> -count)).groupMapReduce(_._1)(_._2)(_ + _).filter(_._2 != 0L)

  /** One of the two collections: a lineage count is positive; a retained delta can be signed or zero. */
  final case class Counted(collection: Collection, field: String, signed: Boolean) {
    def key(of: UUID, tag: String): String = Keys.of(Keys.id(of), Keys.text(digest(tag)))
    def document(of: UUID, tag: String, count: Long): BsonDocument = {
      require(signed || count > 0L, "a lineage tag count is positive")
      require(valid(tag), "a tag is Unicode text")
      Doc("_id" -> Doc.text(key(of, tag)), Tag -> Doc.text(tag), field -> Doc.long(count))
    }
    def checked(of: UUID, document: BsonDocument): (String, Long) = {
      val stored = Stored(collection.name, document)
      val tag = stored.text(Tag)
      val count = stored.long(field)
      if (!valid(tag)) PublicationRows.broken(collection, Tag)
      if (stored.id != key(of, tag)) PublicationRows.broken(collection, "_id")
      if (!signed && count <= 0L) PublicationRows.broken(collection, field)
      tag -> count
    }
    /** Every tag under `of` with its count, at most `limit` of them, in the order of their keys. */
    def under(unit: ReadUnit, of: UUID, limit: Int): Vector[(String, Long)] =
      collection.in(unit).all(Query(Keys.under(Keys.id(of))).sorted(ContentRows.ascending).limited(limit)).map(checked(of, _))
    /** The counts under `of` of those of `tags` that have one: by their keys, [[KeysAsked]] a statement. */
    def of(unit: ReadUnit, of: UUID, tags: Iterable[String]): Map[String, Long] =
      tags.toVector.distinct.map(key(of, _)).grouped(KeysAsked).flatMap(keys => collection.in(unit).all(Query(Filters.in("_id", keys.asJava))).map(checked(of, _))).toMap
    /** What changing the counts under `of` by `by` writes, decided of the unit's state before the unit's first
      * write: `by` names each tag whose count changes, and by how much. */
    def changing(unit: ReadUnit, of: UUID, by: Map[String, Long]): TagWrites = {
      val moved = by.filter(_._2 != 0L)
      TagWrites(this, of, moved, this.of(unit, of, moved.keys))
    }
  }
  def valid(tag: String): Boolean = !tag.codePoints().anyMatch(cp => cp >= Character.MIN_SURROGATE && cp <= Character.MAX_SURROGATE)
  val deltas: Counted = Counted(Collection("ch_tag_deltas", Vector.empty), "d", signed = true)
  val counts: Counted = Counted(Collection("ch_tag_counts", Vector.empty), "n", signed = false)

  /** A change of the counts under `of`, as a unit is about to write it: `by`, the tags whose counts change with the
    * amounts, none of them 0, and `held`, the counts that those tags have in the unit's state. A tag is written by
    * one statement and once: its document is deleted where the count comes to 0, moved by the amount where it has
    * one, and inserted where it has none. So the change writes a document and an index entry for each tag. */
  final case class TagWrites(counted: Counted, of: UUID, by: Map[String, Long], held: Map[String, Long]) {
    /** The counts of the changed tags as the change leaves them, 0 for a tag that it leaves without a document. */
    val left: Map[String, Long] = by.map((tag, amount) => tag -> Math.addExact(held.getOrElse(tag, 0L), amount))
    def documents: Long = by.size.toLong
    def indexEntries: Long = documents * counted.collection.entries
    def write(unit: WriteUnit): Unit = {
      val collection = counted.collection.in(unit)
      def keys(tags: Iterable[String]): Iterator[java.util.List[String]] = tags.toVector.sorted(using TextOrder.codePoints).map(counted.key(of, _)).grouped(KeysAsked).map(_.asJava)
      val (kept, fresh) = by.keys.partition(held.contains)
      val (gone, moved) = kept.partition(left(_) == 0L)
      keys(gone).foreach(group => collection.deleteAll(Filters.in("_id", group)))
      moved.groupBy(by).toVector.sortBy(_._1).foreach((amount, tags) => keys(tags).foreach(group => collection.updateAll(Filters.in("_id", group), Doc("$inc" -> Doc(counted.field -> Doc.long(amount))))))
      collection.insertAll(fresh.toVector.sorted(using TextOrder.codePoints).map(tag => counted.document(of, tag, left(tag))))
    }
  }
}

/** A run of the pieces that a published generation holds: the pieces that the generation `origin` wrote at the
  * ordinals from `lo` to below `hi`. Never empty. */
private[mongodb] final case class PieceRun(origin: UUID, lo: Int, hi: Int)

/** What a source has published, as a search reads it: the document of the search's scope.
  *
  * @param current whether the generation is in a format that this release's readers answer
  * @param retired whether an explicit rebuild retired the generation
  * @param described what the stored members of the published revision's description cost a read
  *                  (`Revisions.described`)
  * @param start the microsecond of the published revision's start (`SearchPolicy.microsecond`); None for a revision
  *              without a start and for a stored start that the rule does not place: to a filter both are no start
  * @param runs the pieces that the generation holds ([[PieceRun]]), in the order of their ordinals; none for a
  *             generation without a piece, whose session is in the corpus all the same
  * @param generated the tags of the generation's pieces, each once, in the order of their code points
  * @param metadata the tags of the published revision's metadata that are not among `generated`, each once */
private[mongodb] final case class PublishedScope(source: UUID, owner: String, generation: UUID, lineage: UUID, profile: String, revision: Int, version: Int, current: Boolean, retired: Boolean,
  described: Long, start: Option[Long], project: Option[String], branch: Option[String], runs: Vector[PieceRun], generated: Vector[String], metadata: Vector[String])

/** The scope documents of the store, one for each source that has published, under the source's id
  * (`ch_published`): what a search reads of a source and selects its pieces by, written whole by the switch that
  * publishes a generation of the source ([[put]]) and by nothing else, but for the two marks that follow the
  * generation's own document ([[relabel]]).
  *
  * | Field | Type | Holds |
  * |---|---|---|
  * | `owner`, `generation`, `lineage`, `profile` | text | the source's owner; the published generation, its lineage and the profile it was published under |
  * | `revision`, `version` | int | the generation's revision, and its version of its lineage |
  * | `current`, `retired` | flag | [[PublishedScope]] |
  * | `described` | long | the cost of the published revision's description |
  * | `start` | long or null | the microsecond of the published revision's start |
  * | `project`, `branch` | text or null | the published revision's |
  * | `runs` | array of {`g` text, `lo` int, `hi` int} | the pieces that the generation holds, no run empty |
  * | `generated`, `metadata` | array of text | the session's tags, each once in the two together |
  * | `folds` | array of text | `TextFold.fold` of each tag, in the order of `generated` and then `metadata` |
  *
  * The index [[Owner]] (`owner`) answers an owner's published sources. A document holds at most
  * `PublicationLimits.runs` runs and tag arrays of `PublicationLimits.tagBytes` together: a switch beyond either is
  * refused before it writes. */
private[mongodb] object Published {
  import SearchPublication as Field
  private val Lineage = "lineage"
  private val Version = "version"
  val Owner: Index = Index("owner", Doc(Field.Owner -> Doc.int(1)), unique = false)
  val collection: Collection = Collection("ch_published", Vector(Owner))
  private def tags(scope: PublishedScope): List[(String, org.bson.BsonValue)] = {
    val all = scope.generated ++ scope.metadata
    List(Field.Generated -> Doc.texts(scope.generated), Field.Metadata -> Doc.texts(scope.metadata), Field.Folds -> Doc.texts(all.map(TextFold.fold)))
  }
  def document(scope: PublishedScope): BsonDocument = {
    require(scope.runs.forall(run => run.lo >= 0 && run.lo < run.hi), "a run of a scope document is not empty")
    require((scope.generated ++ scope.metadata).distinct.size == scope.generated.size + scope.metadata.size, "a tag of a scope document stands once")
    Doc((List("_id" -> Doc.text(scope.source.toString), Field.Owner -> Doc.text(scope.owner), Field.Generation -> Doc.text(scope.generation.toString), Lineage -> Doc.text(scope.lineage.toString),
      Field.Profile -> Doc.text(scope.profile), Field.Revision -> Doc.int(scope.revision), Version -> Doc.int(scope.version), Field.Current -> Doc.flag(scope.current),
      Field.Retired -> Doc.flag(scope.retired), Field.Described -> Doc.long(scope.described), Field.Start -> Doc.optional(scope.start)(Doc.long),
      Field.Project -> Doc.optional(scope.project)(Doc.text), Field.Branch -> Doc.optional(scope.branch)(Doc.text),
      Field.Runs -> Doc.array(scope.runs.map(run => Doc(Field.RunGeneration -> Doc.text(run.origin.toString), Field.RunFrom -> Doc.int(run.lo), Field.RunUntil -> Doc.int(run.hi))))) ++ tags(scope))*)
  }
  /** The scope that a whole document of the collection holds. */
  def scope(document: BsonDocument): PublishedScope = {
    import PublicationRows.*
    val stored = Stored(collection.name, document)
    val generated = stored.texts(Field.Generated)
    val metadata = stored.texts(Field.Metadata)
    if (stored.texts(Field.Folds) != (generated ++ metadata).map(TextFold.fold)) broken(collection, Field.Folds)
    PublishedScope(ContentRows.uuid(collection, "_id", stored.id), stored.text(Field.Owner), id(collection, stored, Field.Generation), id(collection, stored, Lineage), stored.text(Field.Profile),
      stored.int(Field.Revision), stored.int(Version), stored.flag(Field.Current), stored.flag(Field.Retired), stored.long(Field.Described), stored.longOption(Field.Start),
      stored.textOption(Field.Project), stored.textOption(Field.Branch),
      documents(collection, stored, Field.Runs).map(run => PieceRun(id(collection, run, Field.RunGeneration), run.int(Field.RunFrom), run.int(Field.RunUntil))), generated, metadata)
  }
  /** What the source `source` has published, in the unit's state. */
  def get(unit: ReadUnit, source: UUID): Option[PublishedScope] = collection.in(unit).get(source.toString).map(scope)
  /** Writes `scope` whole in the place of the scope document of its source, or as a new one: the one writer of a
    * scope document. One document and [[Collection.entries]] index entries of its unit. */
  def put(unit: WriteUnit, scope: PublishedScope): Unit = collection.in(unit).put(document(scope))

  /** The runs of pieces of a generation of `pieces` pieces that holds `held` of them: the runs as far as the
    * generation has pieces, none of them empty. */
  def runs(held: Vector[Run], pieces: Int): Vector[PieceRun] = Runs.ordinals(held, 0L, pieces.toLong).map(run => PieceRun(run.origin, Math.toIntExact(run.lo._2), Math.toIntExact(run.hi._2)))
  /** The tags of a publication whose pieces carry `generated` and whose revision's metadata has `metadata`: each
    * once, the generation's in the order of their code points. */
  def tagged(generated: Iterable[String], metadata: List[String]): (Vector[String], Vector[String]) = {
    val own = generated.toVector.distinct.sorted(using TextOrder.codePoints)
    (own, metadata.distinct.filterNot(own.toSet).toVector)
  }
  /** The scope document of the source of `claim` for `generation`, the generation that a switch publishes as
    * `version` of its lineage with the runs `holds`: the published revision's filter values and the cost of its
    * description from the claim's snapshot, which is that revision's stored envelope (a claim that is current holds
    * the snapshot that its binding captured from the revision's document), and `generated`, the tags of the
    * generation's pieces. */
  def of(claim: Claim, generation: StoredGeneration, version: Int, holds: Held, generated: Iterable[String]): PublishedScope = {
    val described = claim.snapshot.metadata
    val (own, others) = tagged(generated, described.tags)
    PublishedScope(generation.source, claim.owner, generation.id, generation.lineage, generation.profile, generation.revision, version, generation.current, generation.retired,
      Revisions.described(claim.snapshot), described.startedAt.flatMap(SearchPolicy.microsecond), described.project, described.gitBranch, runs(holds.piece, generation.pieces), own, others)
  }
  /** A flat compatibility scope binds the exact generated set to its own revision, not the current head
    * envelope. An exact empty set wins over the own-origin inverse just like a nonempty one. */
  def ofFlat(owner: String, document: BsonDocument, revision: DescribedRevision, derived: => Set[String], limits: PublicationLimits): PublishedScope = {
    import chronicle.storage.transfer.{Manifest, Refusal, TransferFailure}
    import Manifest.{Kind, Key, Part, rangeOf}
    val gen = GenerationDocs.generation(document)
    val kind = Kind.PublicationTag
    def fail(code: Refusal): Nothing = throw TransferFailure(code, Some(kind), Some(rangeOf(Key(kind, Vector(Part.Id(gen.id))))))
    if (!gen.flat || gen.lineageId.nonEmpty || gen.retired || revision.source != gen.source || revision.revision != gen.revision) fail(Refusal.InvalidRecord)
    val request = revision.request
    val description = request.metadata
    val exact = GenerationDocs.publicationTags(document)
    val generated = if (exact.isDefined) exact.get else {
      val tags = derived
      if (tags.size > GenerationDocs.PublicationTagRows) fail(Refusal.Limit)
      if (!tags.forall(TagCounts.valid)) fail(Refusal.InvalidRecord)
      tags
    }
    val (own, others) = tagged(generated, description.tags)
    val scope = PublishedScope(gen.source, owner, gen.id, gen.id, gen.profile, gen.revision, 0, gen.current, retired = false,
      Revisions.described(request), description.startedAt.flatMap(SearchPolicy.microsecond), description.project, description.gitBranch, runs(gen.holds.piece, gen.pieces), own, others)
    if (tagBytes(scope) > limits.tagBytes || ContentRows.size(Published.document(scope)) > ponygirls.mongodb.MongoStore.DocumentBytes) fail(Refusal.Limit)
    scope
  }
  /** What the three arrays of tags of `scope` measure in its document, in bytes. */
  def tagBytes(scope: PublishedScope): Long = ContentRows.size(Doc(tags(scope)*))
  /** The marks of a published generation written again, `generation` as it is to be: on its own document and,
    * where it is what its source has published, on the scope document's two flags, in one unit. The one place that
    * changes them: an explicit rebuild's publication would retire the source's earlier generations through it. */
  def relabel(unit: WriteUnit, generation: StoredGeneration): Unit = {
    GenerationDocs.mark(unit, generation.id, generation.formatLabel, generation.retired)
    if (get(unit, generation.source).exists(_.generation == generation.id)) {
      collection.in(unit).update(Filters.eq("_id", generation.source.toString), Doc("$set" -> Doc(Field.Current -> Doc.flag(generation.current), Field.Retired -> Doc.flag(generation.retired))))
      ()
    }
  }
}
