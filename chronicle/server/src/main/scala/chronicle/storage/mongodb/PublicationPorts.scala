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
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector.empty
  /** The published generation `generation` of the source `source` as a view of the revision `revision` names it, in
    * the unit's state. It refuses, in the port's order (`SessionReads`, ''Views''): `not-found`, "content view not
    * found", a generation that is not a published generation of this source and this revision; `indexed-view-retired`
    * one that an explicit rebuild retired; `unavailable` one that is not in a current passage format. That the owner's
    * indexing is on is the caller's to require afterwards. Unit C4 fills it: until then the store keeps no
    * generation, and every view that names one is not found. */
  def forView(unit: ReadUnit, source: UUID, generation: UUID, revision: Int): ViewedGeneration = throw DomainError("not-found", "content view not found")
  /** The page of the chunks of `generation` at the ordinals from `offset`, at most `limit` and no further than its
    * chunks: what the page charges a read (the stored costs of its chunks and the derived `{"count"}`), the count of
    * the generation's chunks, and the fetch of the page, which a read runs once it has charged. `bound` is the time
    * bound of each statement of a read under a budget; without one the read is charged nothing, and the costs are not
    * asked for. Unit C4 fills it. */
  def chunkPage(unit: ReadUnit, generation: ViewedGeneration, offset: Int, limit: Int, bound: Option[FiniteDuration]): (Long, Int, () => List[Chunk]) =
    throw new NotBuilt("the page of a generation's chunks", Some("C4"))
}

/** A published generation as a view of its source's session names it ([[PublicationPorts.forView]]): what a read of
  * the session holds of it between the choice of its view and the page of the view's chunks. Unit C4 gives it its
  * members. */
private[mongodb] trait ViewedGeneration

/** The bounds that the units of publications and of the upkeep of what they leave keep ([[Limits.publications]]),
  * given to the storage's constructor so that a suite can make them small: none yet. Unit C4 declares them here, each
  * with its reason, and production's values in [[PublicationLimits.production]]. */
final case class PublicationLimits()
object PublicationLimits {
  val production: PublicationLimits = PublicationLimits()
}
