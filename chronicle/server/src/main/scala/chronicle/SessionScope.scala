package chronicle

import java.nio.charset.StandardCharsets.UTF_8
import java.util.UUID

/** The sessions a search is confined to: those `sessionIds` name, by the id the archive gave each session (a hit's
  * `session.id`), and those `producerSessionIds` name, by the id the producing tool gave ([[SessionScopePolicy.named]]).
  * The scope is the union of both; no id at all is no scope, and the read is over the reader's whole corpus. */
final case class SessionScope(sessionIds: List[UUID],producerSessionIds: List[String]) {
  def isEmpty: Boolean = sessionIds.isEmpty && producerSessionIds.isEmpty
}
object SessionScope {
  val none: SessionScope = SessionScope(Nil,Nil)
}

/** A session that carries a producer's session id, as far as the rule of names reads it: its id, its owner, and the
  * subagent id of its source (None: the session itself, not a subagent of it). */
final case class ProducerSession(id: UUID,owner: String,subagentId: Option[String])

/** What every backend applies to a [[SessionScope]] and to a read by a producer's session id (docs/drafts/
  * 20261202-1955-chronicle-session-scoped-search.md, 5.1 to 5.3). */
object SessionScopePolicy {
  /** The most ids of each list of a scope: the most hits of a result page, so that a page can scope the next search. */
  val maximumIds = 100
  /** The most ids a `conflict` names. */
  val conflictIds = 5
  /** Refuses (`invalid`) a producer's session id that no source can carry: empty, longer than 256 characters
    * (UploadValidation), or not a text of Unicode scalars without NUL. */
  def validateProducerId(id: String): Unit = {
    Check.text(id,256)
    Check(!id.contains('\u0000') && UTF_8.newEncoder().canEncode(id),"invalid","invalid producer session id")
  }
  /** Refuses (`invalid`) a scope with more than [[maximumIds]] ids in a list, or with a producer's id that
    * [[validateProducerId]] refuses. */
  def validate(scope: SessionScope): Unit = {
    Check(scope.sessionIds.size<=maximumIds && scope.producerSessionIds.size<=maximumIds,"invalid","session scope limit")
    scope.producerSessionIds.foreach(validateProducerId)
  }
  /** The sessions a producer's session id names for `reader`, of `carrying`, the sessions the reader may read whose
    * source carries the id: the reader's own; when the reader owns none of them, all of them (the ones shared with the
    * reader). The id is what an uploader said of a transcript, so one owner's sessions do not enter another owner's
    * name while that owner has a session of the name. */
  def named(reader: String,carrying: List[ProducerSession]): List[ProducerSession] = {
    val own=carrying.filter(_.owner==reader)
    if(own.nonEmpty) own else carrying
  }
  /** The one session a read by a producer's session id takes, of the sessions the id names ([[named]]): the only one;
    * of several, the only one that is no subagent's (a producer that gives a session and its subagents one id). None is
    * `not-found`, "session not found", the answer of an id that names nothing; anything else is `conflict`, with the
    * count and at most [[conflictIds]] of the ids, in the order of their texts. */
  def single(names: List[ProducerSession]): UUID = names match {
    case Nil => throw DomainError("not-found","session not found")
    case only :: Nil => only.id
    case several => several.filter(_.subagentId.isEmpty) match {
      case main :: Nil => main.id
      case _ =>
        val ids=several.map(_.id.toString).sorted
        throw DomainError("conflict",s"producer session id names ${ids.size} sessions; read one by sessionId: ${ids.take(conflictIds).mkString(", ")}${if(ids.size>conflictIds) ", ..." else ""}")
    }
  }
}
