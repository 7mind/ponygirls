package chronicle.storage.clickhouse

import chronicle.*
import chronicle.api.*
import java.util.UUID

/** The members of [[SessionArchive]] and [[SessionReads]] that Chronicle's storage on ClickHouse does not have yet,
  * each raising [[NotBuilt]] with the slice of the design's section 7 that builds it. A slice that builds a member
  * takes it out of here. */
private[clickhouse] trait UnbuiltPorts extends SessionArchive with SessionReads {
  private def later(what: String, slice: String): Nothing = throw new NotBuilt(what, slice)
  // Publications, with the passages a generation holds (A3).
  def publishProblems(claim: Claim, rows: ProblemRows): Boolean = later("SessionArchive.publishProblems", "A3")
  def publicationParent(claim: Claim): Option[PublicationParent] = later("SessionArchive.publicationParent", "A3")
  def retire(claim: Claim): Unit = later("SessionArchive.retire", "A3")
  def passages(reader: String, id: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassagesResult = later("PassageReader.passages", "A3")
  def passageSpans(reader: String, id: UUID, passageId: UUID, offset: Int, limit: Int, selector: Option[ContentView]): PassageSpansResult = later("PassageReader.passageSpans", "A3")
  // Find and the context of a message (A4a).
  def searchSessionMessages(reader: String, id: UUID, view: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget): SessionMessageSearchResult =
    later("MessageSearchReader.searchSessionMessages", "A4a")
  def readMessageContext(reader: String, id: UUID, view: ContentView, anchor: Span, beforeBytes: Int, afterBytes: Int, budget: ReadBudget): MessageContextResult =
    later("ContextReader.readMessageContext", "A4a")
}
