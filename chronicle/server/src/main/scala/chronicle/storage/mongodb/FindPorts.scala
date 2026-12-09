package chronicle.storage.mongodb

import chronicle.{ContextReader, DomainError, MessageContextPolicy, MessageSearchCursors, MessageSearchReader, ReadBudget, SessionMessageSearchPolicy, SnapshotProjection, StorageFailure,
  StorageFailureClass, TextFold}
import chronicle.api.{ContentView, MessageContextResult, MessageSearchHit, SessionMessageSearchResult, Span}
import java.util.UUID

/** Find within a session and the context of a message (`StorePart.Find`, `StorePart.Context`): the two narrower
  * traits of `SessionReads`, whole. Each is a read of a session ([[Reads]]) every statement of which is ended
  * after [[ContentLimits.admittedStatement]] whatever the caller's budget, as PostgreSQL's adapters give theirs five
  * seconds, and which answers a statement that was ended so as those adapters do: `deadline`, never an empty or a
  * partial answer. What they read of a revision's messages is [[Find]].
  *
  * The rest of the storage names two things of the concern: this trait and [[FindPorts.collections]]. */
private[mongodb] trait FindPorts extends MessageSearchReader with ContextReader with StorageUnits {
  private def ended[A](what: String)(read: => A): A =
    try read catch { case error: Throwable if StorageFailure.classOf(error).contains(StorageFailureClass.DeadlineExceeded) => throw DomainError("deadline", s"$what statement deadline exceeded") }
  /** The cursors of Find: of this storage's instance, as PostgreSQL's reader has its own; a restart invalidates them. */
  private val searchCursors = new MessageSearchCursors
  /** Find within a session. After the view and the extent of its revision, and the cursor: the positions of a page
    * and of its lookahead, each with the cost of its locator row, by statements over the folds of the revision's
    * messages past the cursor's position ([[Find.matches]]). The locators are bounded and charged by those costs,
    * the lookahead's among them; then the ids of the page are fetched ([[Find.ids]]). */
  def searchSessionMessages(reader: String, id: UUID, selector: ContentView, literal: String, cursor: Option[String], limit: Int, budget: ReadBudget): SessionMessageSearchResult = {
    SessionMessageSearchPolicy.validate(literal, cursor, limit)
    val statement = Some(limits.content.admittedStatement)
    ended("message search")(Reads.answered(this, selector.generationId.nonEmpty, statement) { unit =>
      val (_, selected, _, extent) = Reads.paged(unit, ownerIndexing(unit, _, statement), reader, id, Some(selector), budget, statement)
      val after = searchCursors.decode(reader, id, selected, literal, cursor)
      val found = Find.matches(unit, extent, TextFold.fold(SnapshotProjection.text(literal)), after, limit + 1, statement)
      val bytes = found.iterator.map(_._2).foldLeft(0L)(Math.addExact)
      SessionMessageSearchPolicy.locatorBytes(bytes)
      budget.admit(bytes)
      val page = found.take(limit).map(_._1)
      val ids = Find.ids(unit, extent, page, statement)
      val hits = page.map(position => MessageSearchHit(ids(position), position)).toList
      val next = if (found.size > limit) hits.lastOption.map(hit => searchCursors.encode(reader, id, selected, literal, hit.position)) else None
      SessionMessageSearchResult(selected, hits, next)
    })
  }
  /** The context of a message, under the budget of a context read, which the session's view is charged first:
    * [[Find.context]]. */
  def readMessageContext(reader: String, id: UUID, selector: ContentView, anchor: Span, beforeBytes: Int, afterBytes: Int, budget: ReadBudget): MessageContextResult = {
    MessageContextPolicy.validate(anchor, beforeBytes, afterBytes)
    val bounded = MessageContextPolicy.budget(budget)
    val statement = Some(limits.content.admittedStatement)
    ended("context")(Reads.answered(this, selector.generationId.nonEmpty, statement) { unit =>
      val (_, selected, _, extent) = Reads.paged(unit, ownerIndexing(unit, _, statement), reader, id, Some(selector), bounded, statement)
      Find.context(unit, extent, id, selected, anchor, beforeBytes, afterBytes, bounded, statement)
    })
  }
}
private[mongodb] object FindPorts {
  /** The collections of the concern, which a start makes with their indexes ([[Catalogue]]): none of its own. Find
    * and the context of a message read the collections of content ([[ContentPorts.collections]]). */
  val collections: Vector[Collection] = Vector.empty
}
