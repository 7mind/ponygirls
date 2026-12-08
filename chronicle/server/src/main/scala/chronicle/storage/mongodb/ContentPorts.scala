package chronicle.storage.mongodb

import chronicle.{ReadBudget, SessionArchive, SessionReads}
import chronicle.api.{ChunksResult, ContentView, IngestReceipt, IngestRequest, MessageLocation, MessagesResult, SessionInfo, SessionResult, StatusResult}
import java.util.UUID
import ponygirls.mongodb.MongoStore
import scala.concurrent.duration.*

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
  * the storage's constructor so that a suite can make them small.
  *
  * @param pieceBytes the bytes of a message's text that one piece holds, which the message's head records as its
  *                   step. Production: 65 536. A context read probes and cuts inside one piece, and a probe at the
  *                   end of a piece of 64 KiB took 0.35 to 0.9 ms, against 1.2 to 5.5 ms at 1 MiB
  * @param foldBytes the bytes of the fold of a message's text that one piece's slice holds at the most. Production:
  *                  131 072. A fold has at most one and a half bytes for a byte of its text, so with twice the step
  *                  no message has more slices than steps; no reader relies on it
  * @param rawBytes the bytes of a raw file that one stride holds. Production: 1 MiB
  * @param insertBytes the bytes of documents that one statement of inserts holds at the most, and `insertDocuments`
  *                    their number; a larger document is a statement of its own. Production: 8 MiB and 10 000
  * @param unitBytes the bytes of documents that one unit of an ingest writes at the most, beside the bounds of every
  *                  unit ([[UnitBounds]]); a larger document is written alone. Production: 32 MiB. With a cache of
  *                  1 GiB, units of 33, 65 and 131 MiB of content committed in 0.25 to 0.8 s and one of 196 MiB was
  *                  refused by the server; the largest request of the example configuration (8 MiB of body) writes
  *                  about 30 MiB at the most: its text twice as octets, once and a half as its fold and a tenth of
  *                  that again
  * @param admittedStatement after how long a statement of a read under an admitted budget is ended, and every
  *                          statement of Find and of the context of a message whatever their budget. Production:
  *                          5 seconds, the deadline class of `ReadBudget` and the two reads' own deadline
  *                          (`SessionMessageSearchPolicy`, `MessageContextPolicy`) */
final case class ContentLimits(pieceBytes: Int, foldBytes: Int, rawBytes: Int, insertBytes: Long, insertDocuments: Int, unitBytes: Long, admittedStatement: FiniteDuration) {
  require(pieceBytes >= 1 && rawBytes >= 1 && insertBytes >= 1 && insertDocuments >= 1 && unitBytes >= 1, "a bound of content is positive")
  require(foldBytes >= ContentLimits.ScalarBytes, "a slice of a fold holds at least one scalar")
  require(2L * pieceBytes + foldBytes + ContentLimits.Frame <= MongoStore.DocumentBytes && rawBytes + ContentLimits.Frame <= MongoStore.DocumentBytes, "a piece and a stride are one document each")
  require(admittedStatement >= 1.milli && admittedStatement.toMicros % 1000 == 0, "the bound of a statement is whole milliseconds")
}
object ContentLimits {
  /** The most bytes of one scalar in UTF-8. */
  private val ScalarBytes = 4
  /** What a document of content holds beside its text or its bytes, at the most: the bytes of a fold that follow a
    * slice ([[Cut.FoldLookahead]]), its key and its names. */
  private val Frame = 65536L
  val production: ContentLimits = ContentLimits(pieceBytes = 65536, foldBytes = 131072, rawBytes = 1024 * 1024, insertBytes = 8L * 1024 * 1024, insertDocuments = 10000,
    unitBytes = 32L * 1024 * 1024, admittedStatement = 5.seconds)
}
