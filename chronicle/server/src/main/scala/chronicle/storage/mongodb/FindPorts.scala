package chronicle.storage.mongodb

import chronicle.{ContextReader, MessageSearchReader, ReadBudget}
import chronicle.api.{ContentView, MessageContextResult, SessionMessageSearchResult, Span}
import java.util.UUID

/** Find within a session and the context of a message (`StorePart.Find`, `StorePart.Context`): the two narrower
  * traits of `SessionReads`, whole.
  *
  * Unit C1 builds the concern in this file. The rest of the storage names two things of it: this trait and
  * [[FindPorts.collections]]. */
private[mongodb] trait FindPorts extends MessageSearchReader with ContextReader with StorageUnits {
  private def later(what: String): Nothing = throw new NotBuilt(what, Some("C1"))
  def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget): SessionMessageSearchResult =
    later("MessageSearchReader.searchSessionMessages")
  def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, beforeBytes: Int, afterBytes: Int, budget: ReadBudget): MessageContextResult =
    later("ContextReader.readMessageContext")
}
private[mongodb] object FindPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]). */
  val collections: Vector[Collection] = Vector.empty
}
