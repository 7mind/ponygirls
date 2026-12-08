package chronicle.storage.mongodb

import chronicle.{ReadBudget, SessionArchive, SessionReads}
import chronicle.api.{ChunksResult, ContentView, IngestReceipt, IngestRequest, MessageLocation, MessagesResult, SessionInfo, SessionResult, StatusResult}
import java.util.UUID

/** Content: sources and their revisions (`StorePart.Content`). Of [[SessionArchive]] the ingest and the description
  * of a session; of [[SessionReads]] the description of a session, its messages, the page of a view's chunks, where
  * a message stands and the status page. The other members of the two ports are other concerns': Find and the context
  * of a message ([[FindPorts]]), the claims and the operations of a claimed job ([[JobPorts]]), publications with the
  * passages of a generation ([[PublicationPorts]]). What a claim reads of its revision (`ClaimedMessages`) is this
  * concern's too.
  *
  * The page of a view's chunks is this concern's read over two functions of the publications: the generation that a
  * view names ([[PublicationPorts.forView]]) and the page of a generation's chunks ([[PublicationPorts.chunkPage]]).
  *
  * Unit C1 builds the concern in this file. The rest of the storage names three things of it: this trait,
  * [[ContentPorts.collections]] and [[ContentLimits]]. */
private[mongodb] trait ContentPorts extends SessionArchive with SessionReads with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C1"))
  def ingest(owner: String, request: IngestRequest): IngestReceipt = later("SessionArchive.ingest")
  def session(reader: String, id: UUID): SessionInfo = later("SessionReads.session")
  def readSession(reader: String, id: UUID, selector: Option[ContentView], budget: ReadBudget): SessionResult = later("SessionReads.readSession")
  def messages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): MessagesResult = later("SessionReads.messages")
  def pageChunks(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView], budget: ReadBudget): ChunksResult = later("SessionReads.pageChunks")
  def locateMessage(reader: String, id: UUID, selector: ContentView, messageId: String): MessageLocation = later("SessionReads.locateMessage")
  def statuses(reader: String, offset: Int, limit: Int, budget: ReadBudget): StatusResult = later("SessionReads.statuses")
}
private[mongodb] object ContentPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): the sources, their
    * revisions and the receipts of the requests that became revisions; the content of the revisions, which is the
    * heads and the pieces of the messages and the strides of the raw files; and the ownership of the content that no
    * committed revision holds. */
  val collections: Vector[Collection] = Vector(Sources.collection, Revisions.collection, Receipts.collection, Heads.collection, Pieces.collection, RawStrides.collection, Ingests.collection)
}

/** The bounds that the units of content, of Find and of the context of a message keep ([[Limits.content]]), given to
  * the storage's constructor so that a suite can make them small: none yet. Unit C1 declares them here, each with its
  * reason, and production's values in [[ContentLimits.production]]. */
final case class ContentLimits()
object ContentLimits {
  val production: ContentLimits = ContentLimits()
}
