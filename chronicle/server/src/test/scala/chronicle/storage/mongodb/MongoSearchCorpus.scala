package chronicle.storage.mongodb

import chronicle.{IndexedChunk, ReadBudget, SearchPolicy, TextFold, TextOrder, Wire}
import chronicle.api.{Chunk, IngestRequest}
import io.circe.Json
import java.util.UUID
import org.bson.BsonDocument
import ponygirls.mongodb.{Doc, WriteUnit}

/** A run of the pieces that a published generation holds: the ordinals from `from` to below `until` of the pieces
  * that `generation` wrote. */
final case class PlantedRun(generation: UUID, from: Long, until: Long)

/** The suites' stand-in for what the units of a publication write for a search, until those units are on the line:
  * the collections of the publications that the search index reads, and the documents of a piece and of a published
  * source in the shapes that the search index reads them in ([[SearchEntry]], [[SearchPublication]],
  * [[SearchReads]]). A source and its revisions are written through content's own writers. */
object MongoSearchCorpus {
  private val collections = List(SearchReads.words, SearchReads.vectors, SearchReads.pieces, SearchReads.published)
  /** Makes the collections of the stand-in with their indexes, as a start makes a concern's. */
  def laid(storage: MongoStorage): Unit = storage.direct(direct => collections.foreach(of => direct.ensure(of.name, of.indexes)))

  /** The documents of a piece: its search entry, its vector and the piece itself, each under the piece's key, with
    * the index entries that the three add to a unit. */
  final case class Piece(words: BsonDocument, vector: BsonDocument, piece: BsonDocument, entries: Int)
  def piece(owner: String, source: UUID, generation: UUID, ordinal: Int, indexed: IndexedChunk): Piece = {
    val key = SearchReads.key(generation, ordinal)
    val entry = SearchEntry.of(indexed.chunk)
    def named: List[(String, org.bson.BsonValue)] = List("_id" -> Doc.text(key), SearchEntry.Owner -> Doc.text(owner), SearchEntry.Source -> Doc.text(source.toString),
      SearchEntry.Generation -> Doc.text(generation.toString), SearchEntry.Ordinal -> Doc.int(ordinal))
    val value = Wire.encode(Chunk.codecJson, indexed.chunk)
    Piece(Doc((named ++ entry.fields)*), Doc((named :+ ("v" -> Doc.vector(indexed.vector.map(_.toFloat).toArray)))*),
      Doc("_id" -> Doc.text(key), "value" -> Doc.text(value.noSpaces), "cost" -> Doc.long(ReadBudget.bytes(Json.obj("value" -> value)))),
      entry.entries + SearchReads.vectors.entries + SearchReads.pieces.entries)
  }
  /** Writes the pieces of `generation` at the ordinals from `from` on, in the unit. */
  def pieces(unit: WriteUnit, owner: String, source: UUID, generation: UUID, from: Int, written: Seq[IndexedChunk]): Unit = {
    val documents = written.zipWithIndex.map((indexed, index) => piece(owner, source, generation, from + index, indexed))
    SearchReads.words.in(unit).insertAll(documents.map(_.words))
    SearchReads.vectors.in(unit).insertAll(documents.map(_.vector))
    SearchReads.pieces.in(unit).insertAll(documents.map(_.piece))
  }

  /** The scope document of a published source: the generation with its revision, `request`, and the runs of the
    * pieces it holds, whose tags are `generated`. */
  def scope(owner: String, source: UUID, generation: UUID, revision: Int, profile: String, request: IngestRequest, runs: Seq[PlantedRun], generated: Seq[String], current: Boolean, retired: Boolean): BsonDocument = {
    val own = generated.distinct.sorted(using TextOrder.codePoints)
    val metadata = request.metadata.tags.distinct.filterNot(own.contains)
    Doc("_id" -> Doc.text(source.toString), SearchPublication.Owner -> Doc.text(owner), SearchPublication.Generation -> Doc.text(generation.toString), "lineage" -> Doc.text(generation.toString),
      SearchPublication.Profile -> Doc.text(profile), SearchPublication.Revision -> Doc.int(revision), "version" -> Doc.int(0),
      SearchPublication.Current -> Doc.flag(current), SearchPublication.Retired -> Doc.flag(retired), SearchPublication.Described -> Doc.long(Revisions.described(request)),
      SearchPublication.Start -> Doc.optional(request.metadata.startedAt.flatMap(SearchPolicy.microsecond))(Doc.long),
      SearchPublication.Project -> Doc.optional(request.metadata.project)(Doc.text), SearchPublication.Branch -> Doc.optional(request.metadata.gitBranch)(Doc.text),
      SearchPublication.Runs -> Doc.array(runs.map(run => Doc(SearchPublication.RunGeneration -> Doc.text(run.generation.toString), SearchPublication.RunFrom -> Doc.long(run.from), SearchPublication.RunUntil -> Doc.long(run.until)))),
      SearchPublication.Generated -> Doc.texts(own), SearchPublication.Metadata -> Doc.texts(metadata), SearchPublication.Folds -> Doc.texts((own ++ metadata).map(TextFold.fold)))
  }
  /** A revision of a source without content, as an ingest of `request` describes it. */
  def revision(unit: WriteUnit, source: UUID, number: Int, request: IngestRequest): Unit =
    Revisions.insert(unit, StoredRevision(source, number, UUID.randomUUID(), number, 0, Nil, Vector.fill(32)(0.toByte), extendable = false, None, Revisions.described(request), Revisions.envelope(request)))
  /** A source at its first revision, which `request` describes, with what it has published. */
  def source(unit: WriteUnit, owner: String, id: UUID, request: IngestRequest, published: Option[PublishedGeneration]): Unit = {
    Sources.insert(unit, StoredSource(id, owner, s"planted-$id", 1, tombstone = false, request.source.producerSessionId, request.source.subagentId, published))
    revision(unit, id, 1, request)
  }
  /** A source whose first revision is published as a generation of these pieces, as a switch leaves it: the source
    * with its revision, the pieces under the generation, and the scope document with the one run of them (none for a
    * generation without a piece). */
  def published(unit: WriteUnit, owner: String, id: UUID, request: IngestRequest, generation: UUID, profile: String, written: Seq[IndexedChunk]): Unit = {
    source(unit, owner, id, request, Some(PublishedGeneration(generation, 1, generation, 0)))
    pieces(unit, owner, id, generation, 0, written)
    SearchReads.published.in(unit).insert(scope(owner, id, generation, 1, profile, request, if (written.isEmpty) Nil else List(PlantedRun(generation, 0L, written.size.toLong)),
      written.flatMap(_.chunk.tags), current = true, retired = false))
  }
}
