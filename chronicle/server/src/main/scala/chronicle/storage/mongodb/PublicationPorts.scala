package chronicle.storage.mongodb

import chronicle.{Claim, DomainError, ProblemRows, PublicationParent, SessionArchive, SessionReads, StorageMaintenance}
import chronicle.api.{Chunk, ContentView, PassageSpansResult, PassagesResult}
import java.util.UUID
import ponygirls.mongodb.ReadUnit
import scala.concurrent.duration.FiniteDuration

/** Publications (`StorePart.Publications`): of [[SessionArchive]] the publication of a claim's revision, its parent
  * and the retirement after a switch; of [[SessionReads]] the chunks, the passages and the spans of a view's
  * generation; and the store's upkeep of what publications leave ([[maintenance]]). The other members of the two
  * ports are other concerns' ([[ContentPorts]], [[FindPorts]], [[JobPorts]]).
  *
  * The unit that records a part of a publication tells the storage the part before it writes anything of it
  * ([[StorageUnits.refusing]]).
  *
  * Unit C4 builds the concern in this file. The rest of the storage names three things of it: this trait,
  * [[PublicationPorts.collections]] and [[PublicationLimits]]. */
private[mongodb] trait PublicationPorts extends SessionArchive with SessionReads with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C4"))
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = later("SessionArchive.publishProblems")
  def publicationParent(claim: Claim): Option[PublicationParent] = later("SessionArchive.publicationParent")
  def retire(claim: Claim): Unit = later("SessionArchive.retire")
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = later("PassageReader.passages")
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = later("PassageReader.passageSpans")
  /** [[StorageMaintenance]] on this store. */
  def maintenance: StorageMaintenance = later("StorageMaintenance")
}
private[mongodb] object PublicationPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the staged generations
    * and the generations; the passages, the spans and the pieces that generations wrote; the tags' counts; what is
    * left to remove; and what a search reads of what is published, the words and the vectors of the pieces and the
    * scope documents of the sources. */
  val collections: Vector[Collection] = Vector(StagedDocs.collection, GenerationDocs.collection, PassageDocs.collection, SpanDocs.collection, PieceDocs.collection,
    TagCounts.deltas.collection, TagCounts.counts.collection, Leftovers.collection, SearchDocs.words, SearchDocs.vectors, Published.collection)
  /** The published generation `generation` of the source `source` as a view of the revision `revision` names it, in
    * the unit's state. It refuses, in the port's order (`SessionReads`, ''Views''): `not-found`, "content view not
    * found", a generation that is not a published generation of this source and this revision (one still staged is
    * none); `indexed-view-retired` one that an explicit rebuild retired; `unavailable` one that is not in a current
    * passage format. That the owner's indexing is on is the caller's to require afterwards. */
  def forView(unit: ReadUnit, source: UUID, generation: UUID, revision: Int): ViewedGeneration = Generations.forView(unit, source, generation, revision)
  /** The page of the chunks of `generation` at the ordinals from `offset`, at most `limit` and no further than its
    * chunks: what the page charges a read (the stored costs of its chunks and the derived `{"count"}`), the count of
    * the generation's chunks, and the fetch of the page, which a read runs once it has charged. `bound` is the time
    * bound of each statement of a read under a budget; without one the read is charged nothing, and the costs are not
    * asked for. A page that does not hold exactly its ordinals is `projection`. */
  def chunkPage(unit: ReadUnit, generation: ViewedGeneration, offset: Int, limit: Int, bound: Option[FiniteDuration]): (Long, Int, () => List[Chunk]) =
    Generations.chunkPage(unit, generation, offset, limit, bound)
}

/** A published generation as a view of its source's session names it ([[PublicationPorts.forView]]): what a read of
  * the session holds of it between the choice of its view and the pages of the view's rows. */
private[mongodb] trait ViewedGeneration {
  def id: UUID
  /** Its counts of passages and of pieces: of everything that it holds. */
  def passages: Int
  def pieces: Int
  /** What it holds ([[Held]]): the runs by which a page of its rows is read. */
  def holds: Held
}

/** The bounds that the units of publications and of the upkeep of what they leave keep ([[Limits.publications]]),
  * given to the storage's constructor so that a suite can make them small. A publication beyond `runs`, `tags`,
  * `tagBytes` or `cutBytes` is refused, a storage failure of the class `UnitTooLarge`, before the unit that would
  * write beyond it, each time it is made: such a generation is never published.
  *
  * @param maintenanceRows the most keys that one unit of a removal takes: of the rows of a deleted staged generation,
  *                        of the search entries of a replaced lineage or of superseded pieces, of the pieces of
  *                        discarded embedding parts. Production: 500, as a part of a publication holds. The search
  *                        entries of 500 pieces were deleted in 0.2 s, of 2 000 in 0.8 s; a unit also takes no more
  *                        than the bounds of every unit admit ([[UnitBounds]])
  * @param runs the most runs that a generation holds over its kinds of rows ([[Held]]). Production: 16 384, as the
  *             storage on ClickHouse bounds a lineage's segments: at some 250 bytes a run a generation's document
  *             stays under a third of what a document may hold
  * @param tags the most tags whose counts one switch changes. Production: 12 000. A changed tag is two documents of
  *             the switch's unit, its change deleted and its count written, so 12 000 tags are 24 000 of the 25 000
  *             documents that a unit may write, and the rest holds the switch's own documents and what it leaves to
  *             remove
  * @param tagBytes the most bytes that the tag arrays of a scope document measure together ([[Published.tagBytes]]).
  *                 Production: 8 MiB, half of what a document may hold
  * @param cutBytes the most bytes of a generation's cut as its JSON text. Production: 4 MiB, a quarter of what a
  *                 document may hold */
final case class PublicationLimits(maintenanceRows: Int, runs: Int, tags: Int, tagBytes: Long, cutBytes: Long) {
  require(maintenanceRows >= 1, "a unit of a removal takes at least one key")
  require(runs >= PublicationLimits.RootRuns, "a root holds a run of each kind")
  require(tags >= 0 && tagBytes >= 0 && cutBytes >= 0, "a bound of a publication is not negative")
}
object PublicationLimits {
  /** The runs that a root holds: one of each kind of row. */
  private val RootRuns = Points.kinds.size
  val production: PublicationLimits = PublicationLimits(maintenanceRows = 500, runs = 16384, tags = 12000, tagBytes = 8L * 1024 * 1024, cutBytes = 4L * 1024 * 1024)
}
