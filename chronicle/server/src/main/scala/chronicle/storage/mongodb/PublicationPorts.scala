package chronicle.storage.mongodb

import chronicle.{Claim, ProblemRows, PublicationParent, ReadBudget, SessionArchive, SessionReads, StorageMaintenance}
import chronicle.api.{ChunksResult, ContentView, PassageSpansResult, PassagesResult}
import java.util.UUID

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
  def pageChunks(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): ChunksResult = later("SessionReads.pageChunks")
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = later("PassageReader.passages")
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = later("PassageReader.passageSpans")
  /** [[StorageMaintenance]] on this store. */
  def maintenance: StorageMaintenance = later("StorageMaintenance")
}
private[mongodb] object PublicationPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector.empty
}

/** The bounds that the units of publications and of the upkeep of what they leave keep ([[Limits.publications]]),
  * given to the storage's constructor so that a suite can make them small: none yet. Unit C4 declares them here, each
  * with its reason, and production's values in [[PublicationLimits.production]]. */
final case class PublicationLimits()
object PublicationLimits {
  val production: PublicationLimits = PublicationLimits()
}
