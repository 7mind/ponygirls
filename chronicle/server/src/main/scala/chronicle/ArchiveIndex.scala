package chronicle

import chronicle.api.*
import ponygirls.retrieval.postgres.CandidateSql
import ponygirls.runtime.ServerTimeout
import io.circe.Json
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets.UTF_8
import java.sql.{Connection,ResultSet}
import java.util.{Base64,Locale,UUID}
import scala.util.Try

/** The vector of a term's text (TextTerm.text; ParsedArchiveExpression.textOperands): `operand` is that text. Two terms
  * of one text have one vector. */
final case class ArchiveVector(operand: String,values: List[Double])
/** How an archive index ranks a relevance-ordered page. The rule is the backend's (owner decision Q254), so a relevance
  * cursor names the rule that produced the score it carries and an index refuses the cursor of any other rule
  * ([[ArchivePaging.decode]]): a score means nothing under another rule. `score` is the form of a score's text in a
  * cursor, a regular expression of the rule's own. */
final class ArchiveRanking private (val cursorVersion: Int,val name: Option[String],val score: String) {
  def validScore(text: String): Boolean = text.matches(score)
  override def toString: String = name.fold(s"ArchiveRanking(version $cursorVersion)")(value => s"ArchiveRanking($value)")
}
object ArchiveRanking {
  /** The version of a relevance cursor that names its rule in the member `ranking`. */
  val namedCursorVersion=4
  /** A rule that its cursors name. */
  def named(name: String,score: String): ArchiveRanking = { Check.text(name,128); new ArchiveRanking(namedCursorVersion,Some(name),score) }
  /** The rule of the relevance cursors of version 3, the format from before rules had names: it carries no name, and
    * its version stands for the one rule that ever issued it (PostgreSQL's before the word search, whose successor is
    * PostgresArchiveIndex.ranking), with scores as decimal fractions of at most 40 digits. */
  val unnamed: ArchiveRanking = new ArchiveRanking(3,None,"0(\\.[0-9]{1,40})?")
}
/** The archive: every session a reader may read, by its head, with what is published of it ([[browse]]), and a search
  * of it with the places in the sources that made each row a result ([[sourceSearch]]: [[browse]]'s page, or, by
  * clauses, a page of its own). Unlike [[SearchIndex]], whose corpus is what is published, the archive lists heads
  * whether or not anything is published of them. The expression, the count and `matchedView` below are said of
  * [[browse]] and of a [[sourceSearch]] that is not answered by clauses ([[ArchiveClauses.route]]); what a search by
  * clauses selects, counts and shows is said at [[sourceSearch]]. Whatever its backend:
  *
  * On PostgreSQL and memory `search.index` selects the reader at startup. The literal HEAD fragment
  * rule, its matched views and literal evidence below describe the legacy reader. On the shared reader
  * Lexical searches stemmed words in published pieces (text, summary and tags) and head metadata:
  * no within-word substrings; punctuation-only and stop-only operands select nothing. Unpublished
  * titles can match; unpublished message text, changes ahead of publication and context-only message
  * text do not match by their content. Piece matches name the published view, metadata alone the head.
  * List and clause relevance cursors name their respective ranking rules. Find remains literal.
  *
  *  - '''One state.''' The universe, the page, its count and its evidence come from one state of the store. A read fails
  *    `unavailable`, "indexing policy changed during read; retry the request", when an owner's indexing was switched off
  *    or on between the state it read and its return.
  *  - '''The universe: authorization before matching, counting, ordering and limits.''' The rows are the heads of the
  *    sessions the reader may read ([[SessionReads]]: visibility), published or not, whatever their owners' indexing.
  *    Nothing of another session is a row, is counted, or takes a place in a candidate window. A row shows the head
  *    revision (`head`, whose view has no generation), its last timestamp (the latest of its messages' times, else its
  *    metadata's end, else its start) and message count, the job of the head revision under the owner's target profile
  *    as `SessionReads.statuses` shows a job, and, only while the owner's indexing is on, what is published of the
  *    session: the published view, its format and the published generation's tags among the session's tags
  *    ([[ArchiveRows.tags]]). A published generation that is not in the current passage format fails the page
  *    (`projection`).
  *  - '''Tags.''' A row carries the first [[ArchiveRows.shownTags]] of its session's tags in their order
  *    ([[ArchiveRows.shown]]; owner decision Q111), all of them when the session has no more, and nothing says how
  *    many there are beyond them. The field `tag:` and the order by Tags are decided by the session's whole list: `tag:`
  *    selects a session by any of its tags, also one its row does not show, and Tags orders by the session's first tag.
  *  - '''Times.''' A time of the archive is the instant `java.time.Instant.parse` reads of a text, to the
  *    nanosecond: the last timestamp, which a store derives when it stores a revision, and the bounds `after` and
  *    `before` of an expression, which may also be dates ([[ArchiveRows.holds]]). This is another rule than that of
  *    [[SearchIndex]]'s time filters, and that rule's domain ([[SearchPolicy.places]]) is no limit of it. A start
  *    outside the domain, which only a release before owner decision Q282 stored, is the last timestamp of its
  *    revision like any other instant, where no message has a time and the metadata no end; and a bound may be any
  *    instant. A page compares and orders the times as numbers, so none fails for a stored time or for a bound.
  *  - '''The expression''' (ArchiveExpression) is a Boolean formula over fields and text operands. A field means what
  *    [[ArchiveRows.holds]] says of the row. A text operand is a ''term'' ([[TextTerm]]): in `Semantic` and `Hybrid`
  *    the items that were typed together without a written operator, as one operand with one text; in `Lexical` one
  *    item (owner decisions Q111 and Q112; the grammar is ExpressionSyntax.Dialect.Archive). A term selects, by the
  *    expression's mode: in `Lexical` the heads
  *    that hold it ([[ArchiveProjection.holds]]: its fold occurs in a stored fragment of a metadata value or of a
  *    message's text), an exact rule over every head whose owner's indexing is on; in `Semantic` the sessions with a
  *    piece in the term's ''candidate window'', which is at most [[SearchPolicy.candidatesPerLeg]] pieces nearest to
  *    the vector of the term's text among the pieces of the published generations of the universe's sessions whose
  *    owner's indexing is on and whose rows pass the expression's required field conjuncts
  *    (ParsedArchiveExpression.candidateFilter); in `Hybrid` the sessions of that window and the sessions that the
  *    term's words select: those with ONE piece of the published generation, or with ONE metadata value of the head,
  *    that matches every item of the term in the backend's language of words (which words a text has, how they are
  *    compared and what a quoted item asks beyond its words is the backend's, owner decisions Q254 and Q70; the cut
  *    `WordRule` is there for every backend), among the universe's sessions whose owner's indexing is on. A session
  *    that holds one item in one piece and another item in another piece is not selected by the term's words; a
  *    written AND between the items asks for each by itself. This part has no window: it is complete. A window is
  *    complete or the read fails: when no more pieces than its bound qualify, all of them are in it; a backend that
  *    cannot give a term its nearest pieces fails `unavailable` and returns no partial page. Where the expression
  *    has a required field conjunct and no more pieces qualify than the backend ranks exactly, a window holds the
  *    nearest of the qualifying pieces, by the distances of their stored vectors and not by an approximate index:
  *    the in-memory index ranks every qualifying piece; PostgreSQL counts the qualifying pieces before it ranks
  *    any and ranks a set within its bound of an exact ranking exactly ([[SemanticLegBudget.exactPieces]]; a lower
  *    bound where the publications' recorded piece counts sum to more than [[SemanticLegBudget.gatePieces]]),
  *    while a larger set, and a term of an expression without such a conjunct, may come through its vector index,
  *    whose windows are approximate. On a store that keeps an
  *    embedding space's vectors in the form `text`, ''nearest'' is as [[SearchIndex.search]] says it: an owner's
  *    pieces of one text have one stored vector and one distance, and a distance is between that stored vector, of
  *    2-byte floats, and the operand's vector as the store converts it
  *    (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R9, SV.R15). `NOT` excludes what a term
  *    retrieved. An expression with a
  *    term in a semantic mode needs the vector of each term's text (`unavailable` without one) and fails as
  *    `SearchIndex.search` does for a reader that is no enabled user, while a session of the reader is pending after
  *    a change of the embedding model, and for a profile that is not registered.
  *  - '''The count and its scope.''' `total` counts every row the expression selects, not the page. `textScope` says
  *    what that is a count of: `ExactLexical` when no candidate window was consulted (the mode is `Lexical`, or there is
  *    no text operand), `BoundedCandidateSets` with `annChunkLimitPerOperand` when one was.
  *  - '''`matchedView`''' of a row: the published view when a text operand that is not negated selected it through a
  *    piece (its words in `Hybrid`, its window); else the head's view when one selected it literally (`Lexical`) or by a
  *    metadata value (`Hybrid`); none when none did.
  *  - '''Order.''' A page is `relevanceOrdered` exactly when the query prefers relevance and the expression has a text
  *    operand that is not negated. Otherwise it is in the order of the query's column and direction,
  *    [[ArchiveRows.ordering]]. A relevance-ordered page is ordered by the backend's score ([[ranking]]) descending,
  *    rows of equal score by last timestamp descending, a row without one last, then by session id ascending.
  *  - '''Cursors.''' `nextCursor` is present exactly when rows follow the page in its order. A cursor is bound to the
  *    reader, the expression's text, the column, the direction and the kind of order, and a relevance cursor to the rule
  *    that ranked its page: any other use is `invalid`, before a vector is asked for (Application). Its position is the
  *    last row's key and session id; of a text key that has no bound (title, owner, project, branch, producer, model)
  *    it carries an anchor instead, the row's revision and a digest of the key, which is read again when the cursor is
  *    used: `conflict` when the session is no longer readable at that revision or its key there is another. Pages are
  *    live, each of one state: between two reads rows may move. Over a store that does not change, pages repeat and
  *    skip nothing. */
trait ArchiveIndex {
  /** The rule that ranks this index's relevance-ordered pages, as its cursors name it. */
  def ranking: ArchiveRanking
  /** The rule that ranks this index's pages of a search that is answered by clauses ([[sourceSearch]]), as their
    * cursors name it: its scores are of another rule than [[ranking]]'s, so a cursor of the one is refused,
    * `invalid`, where the other ranks the page, and the page is asked again from its start.
    *
    * '''The stores.''' This member and the answer by clauses of [[sourceSearch]] are built on PostgreSQL
    * ([[PostgresArchiveIndex]]) and in the in-memory archive (`storage.memory.MemorySearch`), which the contract
    * suites run on and which `storage: memory` selects, with their contract cases on the two
    * (`ArchiveClauseSearchContract`). Chronicle's storages on MongoDB and on ClickHouse do not have them until
    * their archive index is built (owner's answer Q591): neither has an object of this port. The storage on
    * MongoDB answers its `NotBuilt` where it is asked for one (`storage.mongodb.UnbuiltPorts.archiveIndex`); the
    * storage on ClickHouse has no such member, and its design builds the archive index in a slice of its own
    * (A4b-2). The cases of a search by clauses have no leg on either storage, as those of the rest of this port
    * (`ArchiveIndexContract`) have none. */
  def searchRanking: ArchiveRanking
  /** One page of the archive: at most `query.limit` rows (1 to 100, else `invalid`) after the cursor's position.
    * `parsed` is `query.expression` parsed; `vectors` holds the vector of the text of each of its terms
    * (`parsed.textOperands`) when its mode is not `Lexical`. Charges nothing. */
  def browse(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector]): ArchiveResult
  /** A search of the archive: a page (at most [[ArchiveSearchPolicy.maximumPageSize]] rows, else `invalid`) with one
    * entry of evidence for each of its rows, in their order: at most [[ArchiveSearchPolicy.maximumMatches]] places in
    * the session's sources. [[ArchiveClauses.route]] says how a request is answered: by the statements of its whole
    * expression, or by its clauses.
    *
    * '''Not by clauses''' (`Lexical`, a request that does not prefer relevance, a clause without a text, more clauses
    * or a longer text than the route's bounds). The page [[browse]] answers for the same arguments, with the places
    * where a text operand that is not negated
    * was found. A row of an owner whose indexing is off, and a row that no such operand selected, has none.
    *
    *  - ''Literal'' evidence (`Lexical` mode): of the head's messages that contain an operand under Find's rule
    *    ([[TextFold.position]] of the operand in the message's text), the first by the operands' order in the
    *    expression and then by the messages' positions; each is the head's view and the span of the operand's first
    *    occurrence in that message, [[TextFold.occurrence]], in UTF-8 bytes of the stored text. A head that holds an
    *    operand only in its metadata has no literal evidence.
    *  - ''Word'' evidence (`Hybrid` mode): for each term that is not negated, in their order, the piece of the
    *    lowest ordinal that holds every item of it: the published view and the bytes of the first item, in typed
    *    order, that the word match asks for and that stands in the piece's text as typed ([[WordRule.place]]), else
    *    the piece's span; its kind is `Literal`. One place a term. An item is asked for when the backend's language
    *    of words leaves something of it to ask: not an item without a word, and not one all of whose words the
    *    backend drops (a stop word, where the backend has such); which items those are is the backend's knowledge.
    *  - ''Semantic'' evidence (not in `Lexical` mode): of the session's pieces in the operands' candidate windows, the
    *    nearest to their operand's vector first (then by the operands' order, the piece's ordinal and its id): each is
    *    the published view, the piece's summary and its spans in their order. A piece is read through its view as the
    *    session reads read one, so a retired or leftover generation fails the read as it fails them.
    *  - Word or literal places first, then semantic pieces not already shown, up to the bound. The operand a place
    *    shows is the text of its term.
    *
    * '''By clauses''' ([[ClauseRoute.Clauses]]: `Semantic` or `Hybrid`, by relevance, every clause with a text). The
    * page is of its own rule, and `vectors` holds the vector of each clause's text ([[ArchiveClause.text]]:
    * `unavailable` without one; an expression of which no clause is left needs none and is answered with no row and a
    * total of zero). The read fails as [[SearchIndex.search]] does for a reader that is no enabled user, while a
    * session of the reader is pending after a change of the embedding model, and for a profile that is not registered.
    *
    *  - ''A clause's candidates'', among the pieces of the published generations of the sessions that the reader
    *    may read, whose owner's indexing is on and whose head passes the clause's fields ([[ArchiveRows.holds]]): at
    *    most [[SearchPolicy.candidatesPerLeg]] pieces nearest to the vector of the clause's text and, in `Hybrid`,
    *    pieces that hold every item of the clause in the backend's language of words; each has the score that
    *    [[SearchIndex.search]] gives a piece of such a window in the expression's mode. Every score
    *    is the backend's, and so is whether its lexical part adds pieces of its own where very many match
    *    (PostgreSQL: [[LexicalRanking]]; the in-memory index always adds its best). A piece that holds every item of
    *    a text the clause excludes is no candidate. In `Hybrid` a piece of a session that waits after a change of
    *    the embedding model (published, without a vector of the deployed space) stays a candidate by its words
    *    alone, scored by its lexical part ([[WordReach.Every]]; owner's answer Q142); in `Semantic` it is none.
    *  - ''The match by a head's metadata'' (`Hybrid` alone): a head, published or not, whose owner's indexing is
    *    on and that passes the clause's fields, is the clause's match when ONE of its metadata values holds every
    *    item of the clause and none holds every item of an excluded text.
    *  - ''The score and the rows.'' A row is a session with a candidate of a clause or a head that is a clause's
    *    match. Its score is, over the clauses, the largest of its best candidate's score and, where its head is the
    *    clause's match, the backend's flat score of a metadata match: matching more clauses, or by a piece and by a
    *    metadata value, adds nothing. The page is `relevanceOrdered`, in the order the header says, and its cursor
    *    names [[searchRanking]]. `total` counts those sessions; `textScope` is `BoundedCandidateSets` with
    *    `annChunkLimitPerOperand`.
    *  - ''`matchedView` and the evidence.'' A row with a candidate is matched in its published view, and its
    *    evidence is of its best candidates, a piece that several clauses found once, at its best score: a piece that
    *    holds its clause's items (`Hybrid`) is one place of kind `Literal`, found as the word evidence above finds a
    *    term's place in a piece, without a summary; any other piece gives its spans in their order with its summary;
    *    up to the bound. The operand a place shows is its clause's text. A piece is read through the row's published
    *    view and checked as a witness above is; one that fails a check fails the read `projection`, and so does a
    *    candidate whose score is no finite number. A row that only its head's metadata selected is matched in the
    *    head's view and has no evidence.
    *
    * Budget: every charge is made to a budget of the read's own of at most [[ArchiveSearchPolicy.maximumSourceBytes]],
    * whatever the caller's, and passed on to `readBudget`; a refusal of either fails the read `read-budget` with
    * nothing returned. Charged, each before it leaves the store: what the backend selects for the page with its
    * lookahead (of a session's tags the list its row carries, [[ArchiveRows.shown]], once, whatever the backend) and
    * for a cursor's anchor, the view of each session evidence is read from ([[SessionReads]]) and the
    * rows of the evidence; by clauses the page's rows alone, which have no lookahead and no anchor, with the views and
    * the rows of the evidence, and nothing for the candidates and the heads that never leave the read. The measure is
    * the port's ([[ReadBudget.bytes]], [[JsonUtf8Size]]) and so is the bound; which
    * rows a backend selects to build a page is its own, so two backends may charge one search differently, while one
    * store charges the same search of the same state the same. The serialized result is at most
    * [[ArchiveSearchPolicy.maximumResultBytes]] (`read-budget`). A read the store cannot finish within
    * [[ArchiveSearchPolicy.statementDeadlineMillis]] a statement fails `deadline`. */
  def sourceSearch(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],readBudget: ReadBudget): ArchiveSearchResult
  /** The sessions the producer's session id `producerSessionId` names for `reader` ([[SessionScopePolicy.named]]): of
    * the sessions the reader may read (heads, published or not) whose source carries the id, the reader's own or, when
    * the reader owns none, the ones shared with the reader; in the order of their ids' texts, read in one state. An id
    * that no readable session carries names none: no answer tells it from an id that only other sessions carry.
    * `invalid` for an id [[SessionScopePolicy.validateProducerId]] refuses, and for an id that names more than
    * [[SessionScopePolicy.maximumSessions]] sessions ([[SessionScopePolicy.lookupBounded]]: refused, never cut, in
    * words of its own, [[SessionScopePolicy.lookupTooManySessions]], which send the caller to a read by the session's
    * id; a scope of that many is refused in the scope's). Charges nothing (ids and owners, of sessions the reader may
    * read); it is a read under `readBudget`'s deadline, as the read of the session it serves. */
  def producerSessions(reader: String,producerSessionId: String,readBudget: ReadBudget): List[ProducerSession]
}
private[chronicle] final case class ArchiveSql(text: String,args: List[Sql.Param])
private[chronicle] final case class ArchiveCursor(query: String,sort: String,direction: String,owner: String,last: Option[String],id: UUID,anchor: Option[RevisionSortAnchor],relevanceScore: Option[String])
/** The cursors of an archive page: formats the port fixes (owner decision Q254), opaque to a client. A cursor is the
  * base64url text of a JSON object that binds the page's reader, expression, column and direction (digests and names)
  * and carries the position `last` and the session id `id` of the page's last row. A column-ordered cursor is version
  * 2 on every backend: `last` is the row's key ([[ArchiveRows.key]]), `null` for none, or an anchor (the revision and a
  * digest of the key) for a column whose key has no bound. A relevance cursor carries `last` as `[score, timestamp]`
  * and names the rule of its score ([[ArchiveRanking]]): version 4 with the member `ranking`, or version 3 for the one
  * rule that has no name. */
object ArchivePaging {
  private val cursorVersion=2
  private[chronicle] def referenced(sort: ArchiveSort): Boolean = sort match {
    case ArchiveSort.Title | ArchiveSort.Owner | ArchiveSort.Project | ArchiveSort.Branch | ArchiveSort.Producer | ArchiveSort.Model => true
    case _ => false
  }
  def page(limit: Int): Unit = Check(limit >= 1 && limit <= 100,"invalid","invalid page bounds")
  def cursor(query: ArchiveQuery,owner: String,value: Option[String],id: UUID,revision: Int): String = {
    val last=if(referenced(query.sort) && value.nonEmpty) RevisionSortAnchor.encode(RevisionSortAnchor.capture(revision,value)) else value.fold(Json.Null)(Json.fromString)
    val json=Json.obj("version"->Json.fromInt(cursorVersion),"query"->Json.fromString(Wire.hash(query.expression)),"owner"->Json.fromString(Wire.hash(owner)),"sort"->Json.fromString(query.sort.toString),"direction"->Json.fromString(query.direction.toString),"last"->last,"id"->Json.fromString(id.toString))
    Base64.getUrlEncoder.withoutPadding.encodeToString(json.noSpaces.getBytes(UTF_8))
  }
  def relevanceCursor(query: ArchiveQuery,owner: String,ranking: ArchiveRanking,score: String,timestamp: Option[String],id: UUID): String = {
    Check(ranking.validScore(score),"internal","invalid ranked archive score")
    val last=Json.arr(Json.fromString(score),timestamp.fold(Json.Null)(Json.fromString))
    val rule=ranking.name.toList.map(name => "ranking"->Json.fromString(name))
    val json=Json.fromFields(List("version"->Json.fromInt(ranking.cursorVersion))++rule++List("query"->Json.fromString(Wire.hash(query.expression)),"owner"->Json.fromString(Wire.hash(owner)),"sort"->Json.fromString(query.sort.toString),"direction"->Json.fromString(query.direction.toString),"last"->last,"id"->Json.fromString(id.toString)))
    Base64.getUrlEncoder.withoutPadding.encodeToString(json.noSpaces.getBytes(UTF_8))
  }
  /** The query's cursor, if it has one: `invalid` unless it is a cursor of this reader, expression, column, direction
    * and kind of order and, when the page is relevance-ordered, of `ranking`. */
  def decode(query: ArchiveQuery,owner: String,relevanceOrdered: Boolean,ranking: ArchiveRanking): Option[ArchiveCursor] = query.cursor.map { value =>
    val parsed=Try {
      val text=UTF_8.newDecoder().decode(ByteBuffer.wrap(Base64.getUrlDecoder.decode(value))).toString
      val c=Wire.parse(text).hcursor
      val expectedVersion=if(relevanceOrdered) ranking.cursorVersion else cursorVersion
      Check(c.get[Int]("version").toTry.get==expectedVersion,"invalid","invalid archive cursor version")
      if(relevanceOrdered) ranking.name.foreach(name => Check(c.get[String]("ranking").toTry.get==name,"invalid","archive cursor of another ranking"))
      val selected=c.get[Json]("last").toTry.get
      val (score,position)=if(relevanceOrdered) {
        val parts=selected.asArray.getOrElse(throw DomainError("invalid","invalid ranked archive cursor"))
        Check(parts.size==2,"invalid","invalid ranked archive cursor")
        val score=parts.head.asString.getOrElse(throw DomainError("invalid","invalid ranked archive score"))
        Check(ranking.validScore(score),"invalid","invalid ranked archive score")
        (Some(score),parts(1))
      } else (None,selected)
      val anchor=if(!relevanceOrdered && referenced(query.sort) && !position.isNull) Some(RevisionSortAnchor.decode(position)) else None
      val last=if(position.isNull || anchor.nonEmpty) None else Some(position.asString.getOrElse(throw DomainError("invalid","invalid archive cursor value")))
      if(relevanceOrdered) last.foreach(v => Check(v.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"),"invalid","invalid numeric archive cursor"))
      val id=c.get[String]("id").toTry.get
      val uuid=UUID.fromString(id)
      Check(uuid.toString==id,"invalid","invalid archive cursor ID")
      last.foreach(v => Check(!v.contains('\u0000') && UTF_8.newEncoder().canEncode(v),"invalid","invalid archive cursor value"))
      ArchiveCursor(c.get[String]("query").toTry.get,c.get[String]("sort").toTry.get,c.get[String]("direction").toTry.get,c.get[String]("owner").toTry.get,last,uuid,anchor,score)
    }.getOrElse(throw DomainError("invalid","invalid archive cursor"))
    Check(parsed.owner==Wire.hash(owner) && parsed.query==Wire.hash(query.expression) && parsed.sort==query.sort.toString && parsed.direction==query.direction.toString,"invalid","cursor belongs to a different archive query")
    parsed
  }
}
/** Lexical v1 literals over folded fragments: a LIKE pattern, and whether a literal has enough trigram keys for the
  * fragment indexes to narrow it. */
private[chronicle] object LexicalCandidates {
  private val trigramWidth=3
  private val minimumTrigrams=2
  def trigrams(value: String): Boolean =
    value.sliding(trigramWidth).filter(_.forall(ch => ch>='a' && ch<='z' || ch>='A' && ch<='Z' || ch>='0' && ch<='9')).map(_.toLowerCase(Locale.ROOT)).distinct.take(minimumTrigrams).size==minimumTrigrams
  def pattern(value: String): String = "%"+value.replace("\\","\\\\").replace("%","\\%").replace("_","\\_")+"%"
}
/** PostgreSQL's query of a term's words in `Hybrid` mode (word-search specification, R7, R8, R41; owner decisions Q111
  * and Q112). Of one item: its words as a phrase or, when the item has parts of its own and the `english` configuration
  * drops none of them, its parts as a phrase. Whether a part is dropped is asked of PostgreSQL: the parts read with
  * `english` and read with `simple`, which has no stop word, have the same number of query nodes. Of a term: the `&&`
  * of the queries of its items, so that ONE word list has to hold every item; the query of a term of one item is that
  * item's, as it was before terms. */
private[chronicle] object OperandWords {
  private val phrase="phraseto_tsquery('english',?)"
  /** An item's query as an SQL expression with its arguments; none for an item without a word. */
  def query(item: String): Option[ArchiveSql] = {
    val words=WordRule.words(item).mkString(" "); val parts=WordRule.parts(item).mkString(" ")
    if(words.isEmpty) None
    else if(parts==words) Some(ArchiveSql(phrase,List(words)))
    else Some(ArchiveSql(s"CASE WHEN numnode($phrase)=numnode(phraseto_tsquery('simple',?)) THEN $phrase||$phrase ELSE $phrase END",List(parts,parts,words,parts,words)))
  }
  /** A term's query; none for a term none of whose items has a word, which has no word part. An item without a word
    * adds nothing, and an item typed twice is asked once. An item all of whose words the `english` configuration drops
    * has a query that is empty, and PostgreSQL's `&&` with an empty query is its other side: such an item adds nothing
    * either, and a term of such items alone has a query that no list matches. */
  def query(term: TextTerm): Option[ArchiveSql] = term.items.distinct.flatMap(query(_: String)) match {
    case Nil => None
    case List(one) => Some(one)
    case several => Some(ArchiveSql(several.map(item => s"(${item.text})").mkString("&&"),several.flatMap(_.args)))
  }
  /** Of `items`, those the word match asks for: the items whose own query is not empty. An item without a word has no
    * query. Whether the `english` configuration drops every word of an item is the store's knowledge, of which the
    * service holds no copy: it is asked of PostgreSQL, as the guard of an item's parts is, by the number of the nodes
    * of the item's query. One statement for all the items given, with one Boolean an item that has a query; none when
    * no item has one. It reads no table. */
  def asked(c: Connection,items: List[String]): Set[String] = {
    val queried=items.distinct.flatMap(item => query(item).map(item -> _))
    if(queried.isEmpty) Set.empty
    else Sql.one(c,queried.map((_,asked) => s"numnode(${asked.text})>0").mkString("SELECT ",",",""),queried.flatMap((_,asked) => asked.args)*) { r =>
      queried.zipWithIndex.collect { case ((item,_),index) if r.getBoolean(index+1) => item }.toSet
    }.get
  }
}
object PostgresArchiveIndex {
  /** PostgreSQL's ranking of a relevance-ordered page, `postgres-terms-1`: for each term that is not negated, 1/61
    * for a literal match (`Lexical`) or a word match (`Hybrid`) and 1/(60+rank) for the session's rank by its nearest
    * piece in the term's window, summed as PostgreSQL `numeric`; a cursor carries the sum's text, a decimal fraction of
    * at most 40 digits. Its predecessor `postgres-words-1` summed the same for every item of what is now one term: a
    * cursor that names it is of another rule, and is refused. */
  val ranking: ArchiveRanking = ArchiveRanking.named("postgres-terms-1",ArchiveRanking.unnamed.score)
  /** PostgreSQL's ranking of a page of a search by clauses, `postgres-clauses-1`
    * (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 6.4): a session's score is the largest, over its
    * clauses, of its best piece's score of the clause as the retrieval of pieces scores a piece ([[PieceRetrieval]]:
    * in `Semantic` 1 less the cosine distance, in `Hybrid` the fused reciprocal ranks) and, where a metadata value
    * of its head matches the clause, the flat 1/61. A cursor carries the score's plain decimal text: a number
    * between -1 and 1 of at most 40 fraction digits. */
  val searchRanking: ArchiveRanking = ArchiveRanking.named("postgres-clauses-1","-?[01](\\.[0-9]{1,40})?")
  /** The lock statement of a search by clauses, sent before the first statement of the retrieval of pieces (the
    * same specification, 4.9), by the expression's mode. A start of another process locks the tables in the order
    * of its migrations, and the statements of a search by clauses name these three in another order than a source
    * search of the release before the stored forms did: this statement names them in that release's order first
    * (StartLockOrderTest pins it for each mode), so that a search and a start wait for each other in no cycle. The
    * mode is the one a read of them takes.
    *
    * `hybridLocks` is also sent by a list request, and by a search that is not answered by clauses, that counts
    * its visible set before its page ([[PostgresArchiveIndex]]: a text that is not lexical under a required
    * field), where the page statement names the lineages' segments before the search rows: where the expression's
    * first term has a word query, whose relations stand before the term's leg. The count names the search rows
    * first, so the lock statement before it keeps the order in which the transaction asked for the three before
    * it counted first. Where the first term has no word query, in `Semantic` and for a term without a word in
    * `Hybrid`, the page names the search rows first, as the count does, and no lock statement is sent. */
  private[chronicle] val semanticLocks = "LOCK TABLE ch_revision_info,ch_search_chunks,ch_lineage_segments IN ACCESS SHARE MODE"
  private[chronicle] val hybridLocks = "LOCK TABLE ch_revision_info,ch_lineage_segments,ch_search_chunks IN ACCESS SHARE MODE"
}
/** `lexical`: the numbers of PostgreSQL's choice of lexical candidates ([[LexicalRanking]]), of which a search by
  * clauses takes the bound of a clause's word leg, as [[PostgresSearch]] takes it; the product's unless a suite
  * gives its own. */
final class PostgresArchiveIndex(db: Database,archive: PostgresArchive,config: Config,budget: SemanticLegBudget,lexical: LexicalRanking) extends ArchiveIndex {
  def this(db: Database,archive: PostgresArchive,config: Config,budget: SemanticLegBudget) = this(db,archive,config,budget,LexicalRanking.production)
  def this(db: Database,archive: PostgresArchive,config: Config) = this(db,archive,config,SemanticLegBudget.production)
  import ArchiveExpression.*
  val ranking: ArchiveRanking = PostgresArchiveIndex.ranking
  val searchRanking: ArchiveRanking = PostgresArchiveIndex.searchRanking
  private val retrieval=new PieceRetrieval(config,budget,lexical)
  private val unicode = "COLLATE \"pg_unicode_fast\""
  /** What a page row carries of the corpus, in every statement: its columns without the metadata lists, which only the
    * word parts of a statement read, and without the session's tags, of which a row carries the first
    * [[ArchiveRows.shownTags]], as `tag_values` ([[shownTags]]). Among them are the columns a session's tag list is
    * built from ([[tagList]]): `metadata`, `generation`, `lineage` and `lineage_version`. */
  private val pageColumns = List("id","owner","revision","published","metadata","source","completion","redacted","last_timestamp","last_timestamp_order","message_count","indexed_revision","generation","published_format","lineage","lineage_version","indexing_allowed",
    "job_id","job_state","job_attempts","job_error","failure_stage","completed_windows","total_windows").map(column => s"c.$column").mkString(",")
  /** A session's whole tag list as an SQL array, in the port's order ([[ArchiveRows.tags]]), from the SQL expressions
    * of the head's metadata and of the published generation's id, lineage and lineage version (all three NULL for a
    * session that shows no publication): the tags of the metadata and the generated ones, each once. The one text of
    * it: the corpus builds it of every session ([[corpus]]) and a page statement of the other form of each row of
    * its page ([[tagsInCorpus]]). */
  private def tagList(metadata: String,generation: String,lineage: String,version: String): String =
    s"ARRAY(SELECT tag FROM (SELECT jsonb_array_elements_text($metadata->'tags') AS tag UNION SELECT generated.tag FROM ${GenerationRows.tags(generation,lineage,version)} generated) tag_values ORDER BY lower(tag $unicode),tag)"
  /** The tags a row carries, as a JSON array: the first [[ArchiveRows.shownTags]] of `tags`, an SQL array in the
    * port's order. The only copy of a session's tags in a page, so the only one a search's page is charged for. */
  private def shownTags(tags: String): String = s"to_json($tags[1:${ArchiveRows.shownTags}])"
  /** Where the statements of a read build a session's tag list (owner decision Q130). In the corpus, of every session
    * the reader may see, when a statement reads the whole lists there: the expression has a field `tag:` anywhere
    * (`predicate`; also negated, in a group, and in the legs' restriction, which is of its conjuncts), or the query
    * orders by Tags (`sort`; also where relevance orders the page and the column's key is not read); those are the
    * statements as they were before the two forms. Else for the rows of the page alone, at most the limit and one, in
    * the page statement's final select, and no other statement of the read builds one. Both forms give a row the same
    * `tag_values`. One function for every statement that sends the corpus: the page statement in each pass
    * ([[compile]]) and the count of a leg's visible set ([[visibleCount]]). */
  private def tagsInCorpus(query: ArchiveQuery,parsed: ParsedArchiveExpression): Boolean = {
    def tagged(value: ArchiveExpression): Boolean = value match {
      case Field(ArchivePredicate.Tag(_)) => true
      case And(left,right) => tagged(left) || tagged(right)
      case Or(left,right) => tagged(left) || tagged(right)
      case Not(nested) => tagged(nested)
      case _ => false
    }
    query.sort==ArchiveSort.Tags || tagged(parsed.expression)
  }
  private val wordWitnesses = "word_witnesses"
  /** `literalPositions`: by term index, the first matching message positions of the head's epoch, for the terms
    * whose candidates name every match (none for a legacy head). */
  private[chronicle] final case class PageRow(value: ArchiveRow,key: Option[String],relevanceScore: Option[String],witnesses: List[ArchiveSemanticWitness],literalPositions: Map[Int,List[Int]],wordWitnesses: List[ArchiveWordWitness],indexingAllowed: Boolean)
  private def insensitive(column: String,value: String): ArchiveSql = ArchiveSql(s"COALESCE(lower(($column) $unicode)=lower(? $unicode),false)",List(value))
  private def predicate(value: ArchivePredicate): ArchiveSql = value match {
    case ArchivePredicate.User(user) => ArchiveSql("c.owner=?",List(user))
    case ArchivePredicate.Tag(tag) => ArchiveSql(s"EXISTS(SELECT 1 FROM unnest(c.tags) item(tag) WHERE lower(item.tag $unicode)=lower(? $unicode))",List(tag))
    case ArchivePredicate.Project(project) => insensitive("c.metadata->>'project'",project)
    case ArchivePredicate.Branch(branch) => insensitive("c.metadata->>'gitBranch'",branch)
    case ArchivePredicate.Producer(producer) => insensitive("c.metadata->>'producer'",producer)
    case ArchivePredicate.Model(model) => insensitive("c.metadata->>'model'",model)
    case ArchivePredicate.YoloProfile(profile) => ArchiveSql(s"COALESCE((${RecordedYoloProfile.sql("c.source")}) COLLATE \"C\"=? COLLATE \"C\",false)",List(profile))
    case ArchivePredicate.Format(format) => insensitive("c.source->>'format'",format.toString)
    case ArchivePredicate.Agent(kind) => ArchiveSql(AgentKind.sql("c.source",kind),Nil)
    case ArchivePredicate.Status(ArchiveStatus.Unscheduled) => ArchiveSql("c.job_id IS NULL",Nil)
    case ArchivePredicate.Status(status) => ArchiveSql("COALESCE(c.job_state=?,false)",List(status.toString))
    case ArchivePredicate.After(time) => ArchiveSql("COALESCE(c.last_timestamp_order>=?::numeric,false)",List(ArchiveProjection.timestampOrder(time)))
    case ArchivePredicate.Before(time) => ArchiveSql("COALESCE(c.last_timestamp_order<?::numeric,false)",List(ArchiveProjection.timestampOrder(time)))
  }
  private def combine(left: ArchiveSql,right: ArchiveSql,operator: String): ArchiveSql = ArchiveSql(s"(${left.text} $operator ${right.text})",left.args++right.args)
  private def expression(value: ArchiveExpression,text: String => ArchiveSql): ArchiveSql = value match {
    case True => ArchiveSql("true",Nil)
    case Text(operand) => text(operand)
    case Field(field) => predicate(field)
    case And(left,right) => combine(expression(left,text),expression(right,text),"AND")
    case Or(left,right) => combine(expression(left,text),expression(right,text),"OR")
    case Not(nested) => val compiled=expression(nested,text); ArchiveSql(s"NOT (${compiled.text})",compiled.args)
  }
  private def sort(query: ArchiveQuery): (String,Boolean) = query.sort match {
    case ArchiveSort.LastTimestamp => ("c.last_timestamp_order",true)
    case ArchiveSort.MessageCount => ("c.message_count::numeric",true)
    case ArchiveSort.Title => (s"lower((c.metadata->>'title') $unicode)",false)
    case ArchiveSort.Owner => (s"lower(c.owner $unicode)",false)
    case ArchiveSort.Project => (s"lower((c.metadata->>'project') $unicode)",false)
    case ArchiveSort.Branch => (s"lower((c.metadata->>'gitBranch') $unicode)",false)
    case ArchiveSort.Producer => (s"lower((c.metadata->>'producer') $unicode)",false)
    case ArchiveSort.Format => (s"lower((c.source->>'format') $unicode)",false)
    case ArchiveSort.Model => (s"lower((c.metadata->>'model') $unicode)",false)
    case ArchiveSort.Status => ("c.job_state",false)
    case ArchiveSort.Tags => (s"lower(c.tags[1] $unicode)",false)
  }
  private def seek(cursor: Option[ArchiveCursor],numeric: Boolean,direction: SortDirection): ArchiveSql = cursor match {
    case None => ArchiveSql("true",Nil)
    case Some(value) => value.last match {
      case None => ArchiveSql("r.sort_key IS NULL AND r.id>?",List(value.id))
      case Some(last) =>
        if(numeric) Check(last.matches("-?[0-9]{1,19}(\\.[0-9]{1,9})?"),"invalid","invalid numeric archive cursor")
        val cast=if(numeric) "::numeric" else ""
        val comparison=if(direction==SortDirection.Asc) ">" else "<"
        ArchiveSql(s"(r.sort_key $comparison ?$cast OR (r.sort_key=?$cast AND r.id>?) OR r.sort_key IS NULL)",List(last,last,value.id))
    }
  }
  private def seekRelevance(cursor: Option[ArchiveCursor]): ArchiveSql = cursor match {
    case None => ArchiveSql("true",Nil)
    case Some(value) =>
      val score=value.relevanceScore.getOrElse(throw DomainError("internal","missing ranked archive cursor score"))
      value.last match {
        case None => ArchiveSql("(r.relevance<?::numeric OR (r.relevance=?::numeric AND r.sort_key IS NULL AND r.id>?))",List(score,score,value.id))
        case Some(timestamp) => ArchiveSql("(r.relevance<?::numeric OR (r.relevance=?::numeric AND (r.sort_key<?::numeric OR r.sort_key IS NULL OR (r.sort_key=?::numeric AND r.id>?))))",List(score,score,timestamp,timestamp,value.id))
      }
  }
  private def resolve(c: Connection,reader: String,query: ArchiveQuery,position: ArchiveCursor,materialization: Option[ReadMaterialization]): ArchiveCursor = position.anchor match {
    case None => position
    case Some(anchor) =>
      val expression=sort(query)._1
      val selection=ReadSources.Query(s"""SELECT $expression AS sort_value FROM (
        SELECT s.owner,i.metadata FROM ch_sources s
        JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=?
        WHERE s.id=? AND ${archive.visible}) c""",List(anchor.revision,position.id,reader,reader,reader))
      materialization.foreach(_.admit(ReadSources.bytes(c,selection)))
      val key=Sql.one(c,selection.sql,selection.args*)(r => Option(r.getString(1)))
        .getOrElse(throw DomainError("conflict","sort cursor anchor unavailable; restart query"))
      position.copy(last=RevisionSortAnchor.resolve(anchor,key),anchor=None)
  }
  /** `stored`: the stored form of the vectors of the configured embedding space, by which a semantic operand's leg
    * is built ([[compile]]); None for a statement without such an operand. */
  private[chronicle] def statement(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],position: Option[ArchiveCursor],stored: Option[StoredVector]): ArchiveSql =
    compile(reader,query,parsed,vectors,position,false,stored)
  /** [[statement]] with the semantic operands of `passes` (by index) evaluated as an execution that names them
    * evaluates them. */
  private[chronicle] def statement(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],position: Option[ArchiveCursor],stored: Option[StoredVector],passes: Map[Int,LegPass]): ArchiveSql =
    compile(reader,query,parsed,vectors,position,false,stored,passes)
  // A term is known by its place in `parsed.terms` (its index): the relations of a statement, the witnesses of a page
  // row and the legs carry that index, and a text node of the expression finds it by its name
  // (ParsedArchiveExpression.termIndex). Only a term's vector is found by a string, the term's text, which two terms
  // of different items may share: they have one vector, and each its own relations.
  /** The terms (indexes) that are not negated and whose matching fragments the page query holds (`e$i`). */
  private def literalCandidates(parsed: ParsedArchiveExpression): List[Int] =
    if(parsed.mode!=SearchMode.Lexical) Nil
    else positiveTerms(parsed).filter(index => LexicalCandidates.trigrams(parsed.terms(index).text))
  private def literalPositions(index: Int): String = s"literal_positions_$index"
  /** The word part of each term of a hybrid expression, by term index: none for a term without a word, and none in
    * another mode. */
  private def wordQueries(parsed: ParsedArchiveExpression): Map[Int,ArchiveSql] =
    if(parsed.mode!=SearchMode.Hybrid) Map.empty else parsed.terms.zipWithIndex.flatMap((term,index) => OperandWords.query(term).map(index -> _)).toMap
  /** The terms (indexes) that are not negated and have a word part, in the terms' order. */
  private def wordOperands(parsed: ParsedArchiveExpression): List[Int] = {
    val words=wordQueries(parsed)
    positiveTerms(parsed).filter(words.contains)
  }

  // Keep source metadata in the ACL-visible corpus. Only the indexed publication and text memberships are gated.
  /** `tags`: whether the corpus builds each session's whole tag list, as the column `tags` ([[tagsInCorpus]]).
    * `lists`: the head's metadata lists as a further column, in a statement with a hybrid text operand that has a word;
    * in every other statement nothing, and the corpus is the text it was before the lists existed.
    * `named`: the corpus is of the sessions that the statement names, by one more condition whose argument, the
    * sessions' ids as one `uuid[]` literal, follows the reader's three: the rows of a page of a search by clauses
    * ([[pageRows]]). Without it the text is the list's. */
  private def corpus(tags: Boolean,lists: String="",named: Boolean): String = s"""corpus AS MATERIALIZED(SELECT s.id,s.owner,s.revision,g.id AS published,i.metadata,i.source,i.completion,i.redacted,i.last_timestamp,i.last_timestamp_order,i.message_count,g.revision AS indexed_revision,g.id AS generation,g.passage_format AS published_format,g.lineage,g.lineage_version,policy.indexing_allowed$lists,
      j.id AS job_id,effective.state AS job_state,effective.attempts AS job_attempts,j.error AS job_error,j.failure_stage,effective.completed_windows,effective.total_windows${if(tags) s",\n      ${tagList("i.metadata","g.id","g.lineage","g.lineage_version")} AS tags" else ""}
      FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision
      CROSS JOIN LATERAL (SELECT ${archive.indexingAllowed} AS indexing_allowed OFFSET 0) policy
      JOIN ch_owner_targets profile ON profile.owner=s.owner LEFT JOIN ch_generations g ON g.id=s.published AND policy.indexing_allowed
      LEFT JOIN ch_jobs j ON j.session_id=s.id AND j.revision=s.revision AND j.profile=profile.profile
      CROSS JOIN ${IndexedJobRead.effective("j","s.owner","policy.indexing_allowed")} effective WHERE ${archive.visible}${if(named) " AND s.id=ANY(?::uuid[])" else ""})"""
  private def annRows(index: Int): String = s"ann_rows_$index"
  /** What a term's leg carries of a search row `ch`. */
  private val legRow="ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal"
  /** The rows of a term's visible set, from the sessions' side: the admitted sessions `c`, the rows of the page's
    * `corpus` whose owner's indexing is on and that pass `restrictions`, the expression's required fields; and of
    * each, in a lateral subquery, its search rows `ch`, asked for by the session's id, that are pieces of its
    * published generation (the corpus's row holds its lineage and version), are of a profile of the configured
    * space and, of the form `piece`, hold a vector of the configured dimensions. `columns`: what the subquery gives
    * of a row. `reach`: the joins by which a reader reaches something of each such row.
    *
    * `OFFSET 0` keeps the subquery one of its own: it is executed for an admitted session and for no other, at most
    * once a session, whatever is estimated of the corpus, and what admits a session names `c` alone and is decided
    * once a session. Written as a join of the corpus with the search rows, the planner was free to scan every search
    * row of the table and to hash the sessions against them, and did so on an archive of a size, where a restriction
    * admitted a few sessions. How a session's rows are reached stays the planner's choice by cost; for a condition
    * on the session's id it is the sessions' index, `ch_search_session`, unless the table is cheaper to scan.
    * Arguments: the space, then those of `restrictions`. */
  private def visibleRows(columns: String,stored: StoredVector,reach: String,restrictions: String): String = {
    val sized=stored match { case StoredVector.Piece => s" AND vector_dims(ch.embedding)=${SearchPolicy.dimensions(config)}"; case _: StoredVector.Text => "" }
    s"corpus c CROSS JOIN LATERAL(SELECT $columns FROM ch_search_chunks ch WHERE ch.session_id=c.id AND ${GenerationRows.piece("c.published","c.lineage","c.lineage_version","ch")} AND ${IndexProfiles.compatibleSql("ch.profile")}$sized OFFSET 0) ch$reach WHERE c.indexing_allowed AND ($restrictions)"
  }
  /** What the index pass of a semantic leg asks of each row `ch` the vector index returns, beside its profile: that its
    * session is one of the corpus whose owner's indexing is on and that passes the metadata restrictions, and then that
    * the row is a piece of that session's published generation. The same rows as `EXISTS corpus c: c.id=ch.session_id
    * AND published AND restrictions` (the corpus has one row a session, and for one with `indexing_allowed` its
    * `published`, `lineage` and `lineage_version` are those of the generation `ch_sources.published` names), asked so
    * that a row costs no scan of the corpus. Written as one subquery correlated on the row over `corpus`, each row the
    * index returned scanned the whole materialized CTE: as many rows as the reader has sessions.
    *
    * The membership's set does not depend on the row: PostgreSQL reads it from the corpus once and hashes it (a hashed
    * SubPlan, while its estimated size fits hash_mem; beyond that it scans the corpus for every row again). The CASE
    * fixes the order, which the planner chooses by estimated cost between conditions joined by AND: a row of a session
    * outside the set costs the probe of the hash table and no lookup. Nothing inside a CASE is pulled up into a join,
    * so the vector index with its order and LIMIT stays the access path. */
  private def indexPassTests(restrictions: String): String =
    s"CASE WHEN ch.session_id IN (SELECT c.id FROM corpus c WHERE c.indexing_allowed AND ($restrictions)) THEN ${GenerationRows.publishedPiece("ch")} END"
  /** The semantic operands' visible set (it is the same for every operand): pieces of the corpus's published generations
    * passing the metadata restrictions, of a compatible profile, counted up to `cap`. Of the form
    * `piece` the rows that hold a vector of the configured dimensions; of the form `text` every such search row,
    * with or without a reference, so that a served piece that has lost its reference makes a leg short
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R12): the count reads no reference and no
    * vector. It reads the corpus, and then the search rows of the admitted sessions, session by session
    * ([[visibleRows]]), until as many as the cap have passed. What is bounded is the number counted: a row of an
    * admitted session that fails a row's test is read and does not count. Sent where a leg that went through the
    * index came back short: after the first pass of an expression without a required field, and before the exact
    * ranking that completes a leg which is still short after its second pass. The count that precedes the legs of
    * an expression under its required fields is [[gatedCount]], of the same rows. */
  private def visibleCount(c: Connection,reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,stored: StoredVector,cap: Int): Long = {
    val restrictions=expression(parsed.candidateFilter,_ => throw DomainError("query","text in candidate metadata restriction"))
    Sql.one(c,s"WITH ${corpus(tagsInCorpus(query,parsed),named=false)} SELECT count(*) FROM (SELECT 1 FROM ${visibleRows("1",stored,"",restrictions.text)} LIMIT ?) visible",
      (List[Sql.Param](reader,reader,reader,EmbeddingSpaceDescriptor.from(config.embedding).id)++restrictions.args++List(cap))*)(_.getLong(1)).get
  }
  /** The count that precedes the legs of an expression under its required fields ([[execute]]): the rows that
    * [[visibleCount]] counts and that an exact leg ranks ([[visibleRows]]), counted behind the gate of the
    * retrieval of pieces ([[PieceRetrieval.gated]], one text for both): up to [[SemanticLeg.visibleCap]] of the
    * budget's `exactScanChunks` where the pieces that the publications of the admitted sessions recorded sum to at
    * most its `gatePieces`, and of its `gatedScanChunks` where they sum to more ([[SemanticLegBudget]] has why).
    * The cap of a bound is one piece above the larger of the bound and a window, as for every count that is read
    * against a bound: 250,001 and 20,001 with the product's bounds, and 1,001 for a bound below a window, which
    * the check of a leg after a walk needs (a leg is short below min(window, the pieces counted)).
    * The gate's sessions are the count's: the rows of `corpus` whose owner's indexing is on and that pass the
    * required fields, each with its published generation, in the order in which `corpus` gives them; `corpus` is
    * made once, as far as the gate and the count ask for rows. The gate reads the published generation's row, the
    * space of its profile and the recorded number of each session that it adds, and no search row.
    *
    * The pieces counted, and whether the recorded pieces were within the gate, which says which limit applied and
    * so which bound the number is read against.
    * Arguments: the reader's three; the space, the fields' and the gate's pieces, for the gate; the space and the
    * fields', for the rows; the two limits. */
  private def gatedCount(c: Connection,reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,stored: StoredVector): (Long,Boolean) = {
    val restrictions=expression(parsed.candidateFilter,_ => throw DomainError("query","text in candidate metadata restriction"))
    val admitted=List[Sql.Param](EmbeddingSpaceDescriptor.from(config.embedding).id)++restrictions.args
    val sessions=s"(SELECT c.published FROM corpus c WHERE c.indexing_allowed AND (${restrictions.text}))"
    Sql.one(c,s"WITH ${corpus(tagsInCorpus(query,parsed),named=false)},${retrieval.gated(sessions,visibleRows("1",stored,"",restrictions.text))}",
      (List[Sql.Param](reader,reader,reader)++admitted++List[Sql.Param](budget.gatePieces)++admitted++List[Sql.Param](SemanticLeg.visibleCap(budget.exactScanChunks),SemanticLeg.visibleCap(budget.gatedScanChunks)))*)(r => (r.getLong(1),r.getBoolean(2))).get
  }

  /** `passes`: how an execution evaluates the windows of the terms that it names (by index), exactly or through
    * the index; a term that it does not name goes through the index. The first execution of a request without a
    * required field names none; the one execution of a request whose set was counted first and found within its
    * bound names every term `Exact` ([[SemanticLeg.complete]], [[SemanticLeg.counted]]).
    * `stored`: the stored form of the vectors of the configured embedding space. Of the form `piece` an operand's leg
    * through the index is the statement of the release before the form `text`. Of the form `text` its index pass scans
    * the space's vector table and takes each entry's pieces that pass the leg's tests ([[StoredVector.Text.nearest]]).
    * An exact pass, of either form, ranks the term's visible set as it is read from the sessions' side
    * ([[visibleRows]]): of the form `piece` by each row's own vector, of the form `text` by the vector that the row's
    * reference names, each read by its key for a row that passed ([[StoredVector.Text.keyed]]). In both forms an
    * operand's `distance`, by which its sessions are ranked, is the operator's between the stored vector and the
    * query's converted one, never a value of the index's own arithmetic
    * (docs/drafts/20261205-2200-chronicle-distinct-vectors-spec.md, SV.R10, SV.R11, SV.R15). */
  private def compile(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],position: Option[ArchiveCursor],witnesses: Boolean,stored: Option[StoredVector],passes: Map[Int,LegPass]=Map.empty): ArchiveSql = {
    val ranked=relevanceOrdered(query,parsed)
    val semantic=parsed.mode!=SearchMode.Lexical
    val lexical=parsed.mode==SearchMode.Lexical
    val hybrid=parsed.mode==SearchMode.Hybrid
    val words=wordQueries(parsed)
    val inCorpus=tagsInCorpus(query,parsed)
    val ctes=List.newBuilder[String]; ctes+=corpus(inCorpus,if(words.isEmpty) "" else ",i.words AS metadata_words",named=false)
    val args=List.newBuilder[Sql.Param]; args++=List(reader,reader,reader)
    val restrictions=expression(parsed.candidateFilter,_ => throw DomainError("query","text in candidate metadata restriction"))
    parsed.terms.zipWithIndex.foreach { case (term,index) =>
      // What a term is to the literal relations and to the embedder: in `Lexical` mode its one item.
      val operand=term.text
      if(lexical) {
        // Lexical v1 already folds whole fields before fragmentation; folding again transforms every candidate on reads.
        // Keep single-key and unextractable patterns on the early-exit path; bind multi-key scans before the corpus join.
        // An epoch head's message fragments are its epoch's below its message count; its metadata fragments are per revision.
        if(LexicalCandidates.trigrams(operand)) {
          ctes+=s"g$index AS MATERIALIZED(SELECT fragment.session_id,fragment.revision FROM ch_archive_fragments fragment WHERE fragment.head_candidate AND fragment.value LIKE lower(? $unicode) ESCAPE '\\')"
          ctes+=s"e$index AS MATERIALIZED(SELECT fragment.epoch,fragment.position FROM ch_epoch_fragments fragment WHERE fragment.head_candidate AND fragment.value LIKE lower(? $unicode) ESCAPE '\\')"
          ctes+=s"l$index AS MATERIALIZED(SELECT c.id FROM corpus c JOIN g$index fragment ON fragment.session_id=c.id AND fragment.revision=c.revision WHERE c.indexing_allowed UNION SELECT c.id FROM corpus c JOIN ch_revisions head ON head.session_id=c.id AND head.revision=c.revision JOIN e$index fragment ON fragment.epoch=head.epoch AND fragment.position<head.message_count WHERE c.indexing_allowed)"
        } else ctes+=s"l$index AS MATERIALIZED(SELECT c.id FROM corpus c WHERE c.indexing_allowed AND (EXISTS(SELECT 1 FROM ch_archive_fragments fragment WHERE fragment.head_candidate AND fragment.session_id=c.id AND fragment.revision=c.revision AND fragment.value LIKE lower(? $unicode) ESCAPE '\\') OR EXISTS(SELECT 1 FROM ch_revisions head JOIN ch_epoch_fragments fragment ON fragment.epoch=head.epoch AND fragment.position<head.message_count WHERE head.session_id=c.id AND head.revision=c.revision AND fragment.head_candidate AND fragment.value LIKE lower(? $unicode) ESCAPE '\\')))"
        args+=LexicalCandidates.pattern(operand); args+=LexicalCandidates.pattern(operand)
      }
      // The sessions with a piece of their published generation whose word list matches, each with the lowest ordinal of
      // such a piece, and the heads with a metadata value whose list matches. No window and no profile: a list has no vector.
      // A list matches a term when it holds every item of it (OperandWords.query): the index answers the conjunction, so
      // what is read of a term of several items is the lists that hold them all.
      // The term's query is a row of its own, which both parts read through a sub-select: written into their
      // predicates, a generic plan would compute it again for every row it rechecks or filters.
      words.get(index).foreach { asked =>
        val query=s"(SELECT query FROM q$index)"
        ctes+=s"q$index AS MATERIALIZED(SELECT ${asked.text} AS query)"
        ctes+=s"w$index AS MATERIALIZED(SELECT w.session_id,min(w.ordinal) AS ordinal FROM ch_search_words w JOIN corpus c ON c.id=w.session_id WHERE w.words @@ $query AND c.indexing_allowed AND ${GenerationRows.piece("c.published","c.lineage","c.lineage_version","w")} GROUP BY w.session_id)"
        ctes+=s"v$index AS MATERIALIZED(SELECT c.id FROM corpus c WHERE c.indexing_allowed AND EXISTS(SELECT 1 FROM unnest(c.metadata_words) value(list) WHERE value.list @@ $query))"
        args++=asked.args
      }
      if(semantic) {
        val dimensions=SearchPolicy.dimensions(config)
        val vector=vectors.find(_.operand==operand).getOrElse(throw DomainError("unavailable","query embedding unavailable"))
        val form=PostgresSearch.compared(stored)
        val value=PostgresSearch.queryVector(form,vector.values,config)
        (form,passes.getOrElse(index,LegPass.Index)) match {
          case (StoredVector.Piece,LegPass.Index) =>
            ctes+=s"a$index AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,ch.embedding <=> ?::vector AS distance FROM ch_search_chunks ch WHERE vector_dims(ch.embedding)=$dimensions AND ${IndexProfiles.compatibleSql("ch.profile")} AND ${indexPassTests(restrictions.text)} ORDER BY ${CandidateSql.annDistance(dimensions,"ch.embedding")} LIMIT ${SearchPolicy.candidatesPerLeg})"
            args+=value; args+=EmbeddingSpaceDescriptor.from(config.embedding).id; args++=restrictions.args; args+=value
          case (StoredVector.Piece,LegPass.Exact) =>
            ctes+=s"a$index AS MATERIALIZED(SELECT $legRow,ch.embedding <=> ?::vector AS distance FROM ${visibleRows(s"$legRow,ch.embedding",StoredVector.Piece,"",restrictions.text)} ORDER BY distance,${SearchPolicy.tieBreakSql("ch.")} LIMIT ${SearchPolicy.candidatesPerLeg})"
            args+=value; args+=EmbeddingSpaceDescriptor.from(config.embedding).id; args++=restrictions.args
          case (text: StoredVector.Text,LegPass.Index) =>
            ctes+=s"a$index AS MATERIALIZED(SELECT ch.id,ch.session_id,ch.revision,ch.generation,ch.ordinal,${text.output("v.embedding")} AS distance FROM ${text.nearest(s"${IndexProfiles.compatibleSql("ch.profile")} AND ${indexPassTests(restrictions.text)}",SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)})"
            args+=value; args+=EmbeddingSpaceDescriptor.from(config.embedding).id; args++=restrictions.args; args+=value
          case (text: StoredVector.Text,LegPass.Exact) =>
            ctes+=s"a$index AS MATERIALIZED(SELECT $legRow,ch.distance FROM ${text.exact(legRow,visibleRows(legRow,text,text.keyed("ch.id"),restrictions.text),SearchPolicy.tieBreakSql("ch."),SearchPolicy.candidatesPerLeg)})"
            args+=value; args+=EmbeddingSpaceDescriptor.from(config.embedding).id; args++=restrictions.args
        }
      }
    }
    def membership(name: String): ArchiveSql = {
      val index=parsed.termIndex(name)
      val parts=(if(lexical) List(s"EXISTS(SELECT 1 FROM l$index WHERE id=c.id)") else Nil)++(if(words.contains(index)) List(s"EXISTS(SELECT 1 FROM w$index WHERE session_id=c.id)",s"EXISTS(SELECT 1 FROM v$index WHERE id=c.id)") else Nil)++
        (if(semantic) List(s"EXISTS(SELECT 1 FROM a$index WHERE session_id=c.id)") else Nil)
      ArchiveSql(parts.mkString("("," OR ",")"),Nil)
    }
    val compiled=expression(parsed.expression,membership)
    val positives=positiveTerms(parsed)
    val terms=List.newBuilder[String]; terms+="0::numeric"
    val joins=List.newBuilder[String]
    if(ranked) positives.foreach { index =>
      if(lexical) terms+=s"CASE WHEN EXISTS(SELECT 1 FROM l$index WHERE id=c.id) THEN 1::numeric/(${SearchPolicy.reciprocalRankConstant}+1) ELSE 0 END"
      if(words.contains(index)) terms+=s"CASE WHEN EXISTS(SELECT 1 FROM w$index WHERE session_id=c.id) OR EXISTS(SELECT 1 FROM v$index WHERE id=c.id) THEN 1::numeric/(${SearchPolicy.reciprocalRankConstant}+1) ELSE 0 END"
      if(semantic) {
        ctes+=s"r$index AS MATERIALIZED(SELECT session_id,rank() OVER(ORDER BY nearest) AS rank FROM (SELECT session_id,min(distance) AS nearest FROM a$index GROUP BY session_id) nearest_session)"
        joins+=s"LEFT JOIN r$index ON r$index.session_id=c.id"
        terms+=s"COALESCE(1::numeric/(${SearchPolicy.reciprocalRankConstant}+r$index.rank),0)"
      }
    }
    def any(prefix: String,column: String,enabled: Boolean): String = if(enabled && positives.nonEmpty) positives.map(i => s"EXISTS(SELECT 1 FROM $prefix$i WHERE $column=c.id)").mkString("("," OR ",")") else "false"
    val lexicalMatch=any("l","id",lexical)
    val semanticMatch=any("a","session_id",semantic)
    // In hybrid a row that a piece selected (its words or its window) is matched in the published view, and one that
    // only a metadata value selected in the head's. A statement without a text operand keeps the text it had.
    val worded=wordOperands(parsed)
    def anyWorded(prefix: String,column: String): List[String] = worded.map(i => s"EXISTS(SELECT 1 FROM $prefix$i WHERE $column=c.id)")
    val pieceMatch=(anyWorded("w","session_id"):+semanticMatch).mkString("("," OR ",")")
    val valueMatch=if(worded.isEmpty) "false" else anyWorded("v","id").mkString("("," OR ",")")
    val matchedView=if(hybrid && parsed.terms.nonEmpty) s"CASE WHEN $pieceMatch THEN c.indexed_revision WHEN $valueMatch THEN c.revision END AS matched_revision,CASE WHEN $pieceMatch THEN c.generation END AS matched_generation"
      else s"CASE WHEN $lexicalMatch THEN c.revision WHEN $semanticMatch THEN c.indexed_revision END AS matched_revision,CASE WHEN NOT $lexicalMatch AND $semanticMatch THEN c.generation END AS matched_generation"
    val score=terms.result().mkString("+")
    val (columnKey,numeric)=sort(query)
    val sortKey=if(ranked) "c.last_timestamp_order" else columnKey
    // A row's tags: the start of the corpus row's list, or, where the corpus has none, of the list built in the final
    // select from the page row's own columns. The outer join's row of NULLs for an empty page has no list: NULL, as
    // every column of a page row is there.
    val (corpusTags,pageTags)=if(inCorpus) (s"${shownTags("c.tags")} AS tag_values,","")
      else ("",s"CASE WHEN page.id IS NOT NULL THEN ${shownTags(s"(${tagList("page.metadata","page.generation","page.lineage","page.lineage_version")})")} END AS tag_values,")
    ctes+=s"matched AS MATERIALIZED(SELECT $pageColumns,$corpusTags$sortKey AS sort_key,($score) AS relevance,$matchedView FROM corpus c ${joins.result().mkString(" ")} WHERE (${compiled.text}))"
    args++=compiled.args
    val cursor=if(ranked) seekRelevance(position) else seek(position,numeric,query.direction)
    val direction=if(ranked || query.direction==SortDirection.Desc) "DESC" else "ASC"
    def order(alias: String): String = (if(ranked) s"$alias.relevance DESC," else "")+s"$alias.sort_key $direction NULLS LAST,$alias.id"
    // The witnesses of a head in a current epoch read its first matching messages, which the epoch's fragments name when
    // each occurrence of the folded literal lies inside one fragment (fragments overlap by overlapScalars).
    val literal=if(witnesses) literalCandidates(parsed) else Nil
    val positions=literal.map { index =>
      s""",(SELECT CASE WHEN EXISTS(SELECT 1 FROM ch_epochs WHERE id=head.epoch AND candidates='current') AND char_length(lower(? $unicode))<=${ArchiveProjection.overlapScalars}
        THEN (SELECT coalesce(jsonb_agg(x.position ORDER BY x.position),'[]'::jsonb) FROM (SELECT DISTINCT f.position FROM e$index f WHERE f.epoch=head.epoch AND f.position<head.message_count ORDER BY f.position LIMIT ${ArchiveSearchPolicy.maximumMatches}) x) END
        FROM ch_revisions head WHERE page.indexing_allowed AND head.session_id=page.id AND head.revision=page.revision) AS ${literalPositions(index)}"""
    }.mkString
    // A witness is a piece of the page row's published generation: its view is that generation and revision.
    val references=if(witnesses && semantic && positives.nonEmpty) {
      val candidates=positives.map(i => s"SELECT $i AS operand,id,ordinal,distance FROM a$i WHERE session_id=page.id").mkString(" UNION ALL ")
      s"(SELECT coalesce(jsonb_agg(to_jsonb(w)), '[]'::jsonb) FROM (SELECT operand,id,page.indexed_revision AS revision,page.generation AS generation FROM ($candidates) candidates ORDER BY distance,operand,ordinal,id LIMIT ${ArchiveSearchPolicy.maximumMatches}) w)"
    } else "'[]'::jsonb"
    // The word witnesses of a page row: for the terms that are not negated, in their order, the lowest ordinal of a
    // piece of the row's published generation that holds every item of the term; as many as a row has matches at most.
    val wordReferences=if(witnesses && worded.nonEmpty) {
      val candidates=worded.zipWithIndex.map((i,place) => s"SELECT $place AS place,$i AS operand,ordinal FROM w$i WHERE session_id=page.id").mkString(" UNION ALL ")
      s",(SELECT coalesce(jsonb_agg(jsonb_build_object('operand',w.operand,'ordinal',w.ordinal) ORDER BY w.place),'[]'::jsonb) FROM (SELECT place,operand,ordinal FROM ($candidates) candidates ORDER BY place LIMIT ${ArchiveSearchPolicy.maximumMatches}) w) AS $wordWitnesses"
    } else ""
    val legRows=if(semantic) parsed.terms.indices.map(index => s",(SELECT count(*) FROM a$index) AS ${annRows(index)}").mkString else ""
    ArchiveSql("WITH "+ctes.result().mkString(",")+s" SELECT counted.total,page.*,${pageTags}page.sort_key::text AS sort_value,page.relevance::text AS relevance_value,$references AS witnesses$positions$wordReferences$legRows FROM (SELECT count(*) AS total FROM matched) counted LEFT JOIN LATERAL(SELECT r.* FROM matched r WHERE (${cursor.text}) ORDER BY ${order("r")} LIMIT ?) page ON true ORDER BY ${order("page")}",args.result()++literal.map(index => parsed.terms(index).text)++cursor.args++List(query.limit+1))
  }
  private def row(r: ResultSet): ArchiveRow = {
    val id=r.getObject("id",classOf[UUID])
    val indexed=Option(r.getObject("indexed_revision",classOf[java.lang.Integer])).map(_.intValue)
    val head=SessionInfo(ContentView(r.getInt("revision"),None),id,r.getString("owner"),r.getInt("revision"),indexed,Wire.decode(Metadata.codecJson,Sql.json(r,"metadata")),Wire.decode(SourceIdentity.codecJson,Sql.json(r,"source")),Completion.parse(r.getString("completion")).get,r.getBoolean("redacted"))
    val published=Option(r.getObject("generation",classOf[UUID])).map(generation => ContentView(indexed.get,generationId=Some(generation)))
    val matched=Option(r.getObject("matched_revision",classOf[java.lang.Integer])).map(revision => ContentView(revision.intValue,Option(r.getObject("matched_generation",classOf[UUID]))))
    val job=Option(r.getObject("job_id",classOf[UUID])).map(jobId => JobInfo(jobId,id,head.revision,JobState.parse(r.getString("job_state")).get,r.getInt("job_attempts"),Option(r.getString("job_error")),r.getInt("completed_windows"),Option(r.getObject("total_windows",classOf[java.lang.Integer])).map(_.intValue),Option(r.getString("failure_stage")).map(IndexingFailureStage.parse(_).getOrElse(throw DomainError("internal","invalid persisted failure stage")))))
    val tags=Sql.json(r,"tag_values").as[List[String]].getOrElse(throw DomainError("projection","invalid projected tags"))
    val stored=Option(r.getString("published_format"))
    val format=published.map(_ => if(stored.exists(GenerationRows.formats.contains)) PassageFormat.ContextAwareProblems else throw DomainError("projection","published generation is not in the current passage format"))
    ArchiveRow(head,published,matched,Option(r.getString("last_timestamp")),r.getInt("message_count"),tags,job,format)
  }
  def producerSessions(reader: String,producerSessionId: String,readBudget: ReadBudget): List[ProducerSession] = {
    SessionScopePolicy.validateProducerId(producerSessionId)
    val materialization=ReadMaterialization(readBudget)
    db.transaction { c =>
      c.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ)
      materialization.begin(c)
      ProducerSessionRows.named(c,archive.visible,reader,List(producerSessionId),SessionScopePolicy.lookupBounded).getOrElse(producerSessionId,Nil)
    }.sortBy(_.id.toString)
  }
  def browse(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector]): ArchiveResult =
    IndexedRead.transaction(db)(c => execute(c,reader,query,parsed,vectors,None)._1)
  def sourceSearch(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],readBudget: ReadBudget): ArchiveSearchResult = {
    ArchiveSearchPolicy.page(query.limit)
    val bounded=ReadMaterialization(ArchiveSearchPolicy.budget(readBudget))
    // Every statement of either route is sent inside this one mapping of a statement that its deadline ended.
    try ArchiveClauses.route(query,parsed) match {
      case ClauseRoute.Clauses(clauses) => searchByClauses(reader,query,parsed,clauses,vectors,bounded)
      case ClauseRoute.Statements => searchByStatements(reader,query,parsed,vectors,bounded)
    } catch {
      case error if PostgresFailures.statementCancelled(error) => throw DomainError("deadline","archive search statement deadline exceeded")
    }
  }
  /** A search that is not answered by clauses: [[browse]]'s page of the whole expression, with its evidence. */
  private def searchByStatements(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],bounded: ReadMaterialization): ArchiveSearchResult =
    IndexedRead.transaction(db) { c =>
      Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),ArchiveSearchPolicy.statementDeadlineMillis)
      val (page,selected)=execute(c,reader,query,parsed,vectors,Some(bounded))
      // The items whose place is sought in a term's piece are those the word match asks for (OperandWords.asked). A
      // term of one item that has a word place is asked for whole, and nothing is read for it. Of the terms of several
      // items the store is asked once a search, in one statement, and only when a row of the page has the word place of
      // such a term; what it answers is not charged: it is no row of a source.
      val several=selected.flatMap(_.wordWitnesses.map(_.operand)).distinct.filter(index => parsed.terms(index).items.size>1)
      val asked=if(several.isEmpty) Set.empty[String] else OperandWords.asked(c,several.flatMap(index => parsed.terms(index).items))
      def sought(term: Int): List[String] = { val items=parsed.terms(term).items; if(items.size==1) items else items.filter(asked) }
      val evidence=selected.map { value =>
        ArchiveSearchEvidence(value.value.head.id,ArchiveSearchWitnesses.read(c,archive,reader,value.value,parsed,value.witnesses,value.literalPositions,value.wordWitnesses.map(witness => ArchiveWordPlace(witness,sought(witness.operand))),value.indexingAllowed,bounded))
      }
      ArchiveSearchPolicy.result(ArchiveSearchResult(page,evidence))
    }

  // Search by clauses (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, section 6).
  /** The fields of a formula of fields. */
  private def fields(filter: ArchiveExpression): List[ArchivePredicate] = filter match {
    case Field(field) => List(field)
    case And(left,right) => fields(left)++fields(right)
    case Or(left,right) => fields(left)++fields(right)
    case Not(nested) => fields(nested)
    case _ => Nil
  }
  private def tagged(filters: List[ArchiveExpression]): Boolean = filters.flatMap(fields).exists { case ArchivePredicate.Tag(_) => true; case _ => false }
  private def staged(filters: List[ArchiveExpression]): Boolean = filters.flatMap(fields).exists { case ArchivePredicate.Status(_) => true; case _ => false }
  /** A clause's fields as a condition on a row `c` ([[predicate]]). */
  private def condition(filter: ArchiveExpression): ArchiveSql = expression(filter,_ => throw DomainError("internal","a text among the fields of a clause"))
  /** The joins of the job of a head revision under its owner's target profile, as [[corpus]] has them: of the
    * session, owner and head revision given as SQL expressions, and of the SQL expression of whether the owner's
    * indexing is on. They give `j` and `effective`. */
  private def jobJoins(session: String,owner: String,revision: String,allowed: String): String =
    s" JOIN ch_owner_targets profile ON profile.owner=$owner LEFT JOIN ch_jobs j ON j.session_id=$session AND j.revision=$revision AND j.profile=profile.profile CROSS JOIN ${IndexedJobRead.effective("j",owner,allowed)} effective"
  /** The admission of a clause for the retrieval of pieces ([[PieceRetrieval]]; the specification's 4.2): the
    * relation `admitted`, one row a session the reader may read whose owner's indexing is on, that has a published
    * generation and whose head passes the clause's fields. The fields are [[predicate]]'s conditions on a row `c`,
    * so an inner select gives `c` the columns that the clause's fields read and no other: without a field the
    * relation reads no revision's row; with any field but `user:` the head's row; with `tag:` the session's whole
    * tag list ([[tagList]]); with `status:` the job of the head revision. For a clause without a field it also
    * gives the list of ids ([[Admission.ids]]), by the agents' own builder ([[PostgresSearch.admittedIds]]: one
    * text in both doors), which the clause's walk of the vector index takes in the place of the relation. Under a
    * field, of any kind, it gives none: the list holds every session that the reader is admitted to, and the walk
    * and the word leg would read it in the place of the clause's sessions.
    *
    * Under a field it gives the relation's select for one session ([[Admission.session]]), but for a clause that
    * has a field `tag:` anywhere in its formula. The select is the relation's inner select for the one session,
    * built from the relation's own columns, joins and condition. Beside the source `s` and its published
    * generation `g`, which the retrieval's test of a piece names ([[PieceRetrieval]]), it has the row `c` as a
    * lateral select of those columns, so the clause's condition is one text in the relation and in the select. A
    * field is of the session's head in it as in the relation: both take one value of the joins (the agents'
    * filter is of the published generation's revision, [[PostgresSearch.admitted]]). It asks the owner of the
    * owners whose sessions the index shows the reader ([[PostgresArchive.indexedOwners]]) and the source for no
    * tombstone, which is what the relation asks of a source ([[PostgresArchive.indexVisible]]). Its arguments are
    * the relation's. With it a clause's walk of the vector index tests each row itself and reads no relation; the
    * walk's statement holds the relation only with a word leg, whose first branch, behind the leg's gate and where
    * the text has an indexable part, reads the word index up to one list more than its bound and, where the lists
    * are at most the bound, tests those rows by the same select ([[PieceRetrieval.candidates]]). The count and the
    * statement that ranks a clause's pieces exactly read the relation, with the select or without it. A clause
    * with `tag:` has no select, and its walk asks the relation for each row's session: the select would build the
    * session's whole tag list ([[tagList]]) for each tested row for which a tag's condition is evaluated, where
    * the relation evaluates a tag's condition for a session and not for each walked piece. */
  private[chronicle] def admitted(reader: String,filter: ArchiveExpression): Admission = {
    val asked=fields(filter)
    val described=asked.exists { case ArchivePredicate.User(_) => false; case _ => true }
    val tags=tagged(List(filter)); val jobs=staged(List(filter))
    val columns="s.id,s.owner,g.id AS published,g.lineage,g.lineage_version"+(if(described) ",i.metadata,i.source,i.last_timestamp_order" else "")+
      (if(tags) s",${tagList("i.metadata","g.id","g.lineage","g.lineage_version")} AS tags" else "")+(if(jobs) ",j.id AS job_id,effective.state AS job_state" else "")
    val joins=(if(described) " JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision" else "")+(if(jobs) jobJoins("s.id","s.owner","s.revision",archive.indexingAllowed) else "")
    val passed=condition(filter)
    val one=Option.when(filter!=True && !tags)((id: String) => SearchStatement(s"SELECT true FROM ch_sources s JOIN ch_generations g ON g.id=s.published$joins CROSS JOIN LATERAL(SELECT $columns) c WHERE s.id=$id AND s.owner=ANY(ARRAY(${archive.indexedOwners})) AND NOT s.tombstone AND (${passed.text})",
      List[Sql.Param](reader,reader,reader)++passed.args))
    Admission(SearchStatement(s"admitted AS MATERIALIZED(SELECT c.id,c.published,c.lineage,c.lineage_version FROM (SELECT $columns FROM ch_sources s JOIN ch_generations g ON g.id=s.published$joins WHERE ${archive.indexVisible}) c WHERE (${passed.text}))",
      List[Sql.Param](reader,reader,reader)++passed.args),filtered=filter!=True,scope=None,ids=Option.when(filter==True)(PostgresSearch.admittedIds(archive,reader)),session=one)
  }
  /** The final select of a clause's statement, after the relations of the retrieval of pieces: of each session its
    * [[ArchiveSearchPolicy.maximumMatches]] best pieces, in the order of the retrieval's own ties, each with its
    * score's text and whether its list satisfies the clause's word query; and the vector leg's row count on every
    * row, by an outer join, so that a clause without a candidate has one row. */
  private val best=s" SELECT n.ann_rows,p.session_id,p.id,p.ordinal,p.score::text AS score,p.lex>0 AS worded FROM (SELECT count(*) AS ann_rows FROM ann) n LEFT JOIN LATERAL("+
    s"SELECT x.* FROM (SELECT s.session_id,s.id,s.ordinal,s.score,s.lex,row_number() OVER(PARTITION BY s.session_id ORDER BY s.score DESC,${SearchPolicy.tieBreakSql("s.")}) AS place FROM scored s) x WHERE x.place<=${ArchiveSearchPolicy.maximumMatches}) p ON true"
  /** A clause as the store is asked for it. `words`: its word query, in `Hybrid` mode, for a clause with a word.
    * `excluded`: the word queries of its excluded terms that have a word, in the order of the terms' names. */
  private final case class AskedClause(clause: ArchiveClause,words: Option[ArchiveSql],excluded: List[ArchiveSql])
  /** The statement of the heads (6.4), sent once a request after the last clause, with the clauses (by place, from
    * 0) of which a row says whether the head is their metadata match (`m1`, ...: the place and one).
    *
    * Where a clause has a word query: one pass over the heads the reader may read. A row for every head that is a
    * metadata match of a clause and for every head of `candidates`, with the order's second key, the matches, and
    * the flat score as PostgreSQL's `numeric` gives it. A head is the metadata match of a clause when its owner's
    * indexing is on, it passes the clause's fields, ONE of its metadata values holds every item of the clause (its
    * word list satisfies the clause's word query) and no metadata value of it satisfies the word query of an
    * excluded term of the clause. Each head's row of `ch_revision_info` is read once, by its key, whatever the
    * number of clauses, and the candidates' ids are one hashed set.
    *
    * Else (`Semantic`, and `Hybrid` where no clause has a word): the heads of `candidates` by their keys, with the
    * order's second key; no head is a metadata match. */
  private def heads(reader: String,asked: List[AskedClause],candidates: List[UUID]): (ArchiveSql,List[Int]) = {
    val ids=candidates.map(_.toString).distinct.sorted.mkString("{",",","}")
    val worded=asked.zipWithIndex.collect { case (AskedClause(clause,Some(words),excluded),place) => (place,clause,words,excluded) }
    if(worded.isEmpty) (ArchiveSql(s"SELECT s.id,i.last_timestamp_order::text AS last_timestamp FROM ch_sources s JOIN ch_revision_info i ON i.session_id=s.id AND i.revision=s.revision WHERE s.id=ANY(?::uuid[]) AND ${archive.visible}",List(ids,reader,reader,reader)),Nil)
    else {
      val filters=worded.map(_._2.filter)
      val tags=tagged(filters); val jobs=staged(filters)
      val columns="h.id,h.owner,h.indexing_allowed,i.metadata,i.source,i.last_timestamp_order,i.words AS metadata_words"+
        (if(tags) s",${tagList("i.metadata","g.id","g.lineage","g.lineage_version")} AS tags" else "")+(if(jobs) ",j.id AS job_id,effective.state AS job_state" else "")
      val joins=(if(tags) " LEFT JOIN ch_generations g ON g.id=h.published AND h.indexing_allowed" else "")+(if(jobs) jobJoins("h.id","h.owner","h.revision","h.indexing_allowed") else "")
      val queries=worded.flatMap((place,_,words,excluded) => (s"${words.text} AS q${place+1}",words.args)::excluded.zipWithIndex.map((query,index) => (s"${query.text} AS x${place+1}_${index+1}",query.args)))
      def value(test: String): String = s"EXISTS(SELECT 1 FROM unnest(c.metadata_words) value(list) WHERE $test)"
      val matches=asked.indices.toList.map { place =>
        worded.find(_._1==place) match {
          case None => (s"false AS m${place+1}",List.empty[Sql.Param])
          case Some((_,clause,_,excluded)) =>
            val passed=condition(clause.filter)
            val unmade=excluded.indices.map(index => s"value.list @@ (SELECT a.x${place+1}_${index+1} FROM asked a)")
            (s"(c.indexing_allowed AND (${passed.text}) AND ${value(s"value.list @@ (SELECT a.q${place+1} FROM asked a)")}${if(unmade.isEmpty) "" else s" AND NOT ${value(unmade.mkString(" OR "))}"}) AS m${place+1}",passed.args)
        }
      }
      val places=asked.indices.toList.map(place => s"r.m${place+1}")
      (ArchiveSql(s"WITH heads AS MATERIALIZED(SELECT s.id,s.owner,s.revision,s.published,${archive.indexingAllowed} AS indexing_allowed FROM ch_sources s WHERE ${archive.visible}),"+
        s"c AS MATERIALIZED(SELECT $columns FROM heads h CROSS JOIN LATERAL(SELECT i.metadata,i.source,i.last_timestamp_order,i.words FROM ch_revision_info i WHERE i.session_id=h.id AND i.revision=h.revision OFFSET 0) i$joins),"+
        s"asked AS MATERIALIZED(SELECT ${queries.map(_._1).mkString(",")}) "+
        s"SELECT r.id,r.last_timestamp_order::text AS last_timestamp,${places.mkString(",")},(1.0/(${SearchPolicy.reciprocalRankConstant}+1))::text AS flat FROM (SELECT c.id,c.last_timestamp_order,${matches.map(_._1).mkString(",")} FROM c OFFSET 0) r "+
        s"WHERE ${places.mkString(" OR ")} OR r.id IN (SELECT x.id FROM unnest(?::uuid[]) x(id))",
        List[Sql.Param](reader,reader,reader)++queries.flatMap(_._2)++matches.flatMap(_._2)++List[Sql.Param](ids)),asked.indices.toList)
    }
  }
  private val pageCursor="ch_archive_search_rows"
  /** The statement of a page's rows (6.5): the list's row ([[corpus]], [[pageColumns]], [[tagList]], [[shownTags]])
    * of the sessions it names, each with the tags its row carries, built from the row's own columns, and without a
    * matched view, which the merge decides. Its first row carries no session but the bytes that the rows are
    * charged: of each row what a page relation is charged ([[execute]]), every column but `indexing_allowed`. So
    * one statement reads the rows, and what they are charged is known before one of them is fetched. Arguments:
    * the reader's three, then the sessions' ids as one `uuid[]` literal. */
  private val pageRows=s"WITH ${corpus(false,named=true)},page AS MATERIALIZED(SELECT $pageColumns,${shownTags(s"(${tagList("c.metadata","c.generation","c.lineage","c.lineage_version")})")} AS tag_values,NULL::integer AS matched_revision,NULL::uuid AS matched_generation FROM corpus c) "+
    "SELECT framed.* FROM (SELECT 0 AS frame,measured.page_bytes,page.* FROM (SELECT coalesce(sum(octet_length(convert_to((to_jsonb(p)-ARRAY['indexing_allowed']::text[])::text,'UTF8'))::numeric),0) AS page_bytes FROM page p) measured LEFT JOIN page ON false "+
    "UNION ALL SELECT 1,NULL::numeric,page.* FROM page) framed ORDER BY framed.frame"
  /** A search that is answered by clauses (6.2 to 6.6). Before the store is read: a cursor of another reader,
    * expression, order or ranking is refused. In one transaction, a statement at most
    * [[ArchiveSearchPolicy.statementDeadlineMillis]]: what a semantic leg needs of the reader
    * ([[IndexProfiles.semantic]]); the vector of each clause's text; the lock statement of the mode; for each clause
    * in order one retrieval of pieces, under the clause's fields, in `Hybrid` with the wider reach of the word leg
    * for a clause with a word ([[WordReach.Every]]: a session that waits after a change of the embedding model stays
    * found by the words of its pieces); the statement of the heads; the merge, which orders and counts the
    * sessions and takes the page after the cursor's position; the statement of the page's rows; and each row's
    * places. A request whose every clause was dropped is answered empty after the checks of the reader, with no
    * statement of a leg. */
  private def searchByClauses(reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,clauses: List[ArchiveClause],vectors: List[ArchiveVector],bounded: ReadMaterialization): ArchiveSearchResult = {
    val position=ArchivePaging.decode(query,reader,true,searchRanking)
    IndexedRead.transaction(db) { c =>
      Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),ArchiveSearchPolicy.statementDeadlineMillis)
      val hybrid=parsed.mode==SearchMode.Hybrid
      // The floor of the lists' working memory, as a search that is not answered by clauses has it for a term.
      if(hybrid && clauses.nonEmpty) ArchiveSearchPolicy.configureLexical(c)
      val stored=IndexProfiles.semantic(c,reader,archive,IndexProfileCatalog.current(config).preferred)
      val sessions=if(clauses.isEmpty) Nil else {
        SemanticLeg.configure(c,budget)
        val asked=clauses.map(clause => AskedClause(clause,if(hybrid) OperandWords.query(TextTerm(clause.items)) else None,clause.excluded.toList.sortBy(_.name).flatMap(OperandWords.query(_: TextTerm))))
        // What a search refuses before it reads a piece is refused before its lock statement: a missing vector, a malformed one.
        val texts=asked.map { one =>
          val vector=vectors.find(_.operand==one.clause.text).getOrElse(throw DomainError("unavailable","query embedding unavailable"))
          PostgresSearch.queryVector(stored,vector.values,config)
          PieceText(parsed.mode,vector.values,one.words.map(words => WordQuery(words.text,words.args)),if(one.words.isDefined) WordReach.Every else WordReach.Embedded,one.excluded.map(words => WordQuery(words.text,words.args)))
        }
        Sql.exec(c,if(hybrid) PostgresArchiveIndex.hybridLocks else PostgresArchiveIndex.semanticLocks)
        val pieces=asked.zip(texts).zipWithIndex.flatMap { case ((one,text),place) =>
          def read(r: ResultSet): (Long,Option[ArchiveClausePiece]) = (r.getLong("ann_rows"),Option(r.getObject("session_id",classOf[UUID])).map { session =>
            val piece=r.getObject("id",classOf[UUID])
            val ordinal=r.getInt("ordinal"); val placed=if(r.wasNull()) None else Some(ordinal)
            ArchiveClausePiece(place,session,piece,placed,ArchiveClauseMerge.score(r.getString("score"),session,piece),r.getBoolean("worded"))
          })
          retrieval.run(c,admitted(reader,one.clause.filter),text,stored)(plan => SearchStatement(plan.sql+best,plan.args,plan.ann))(read)(_.head._1).flatMap(_._2)
        }
        // The rows of the heads are ids, numbers and flags that never leave the read: not charged.
        val (statement,matchable)=heads(reader,asked,pieces.map(_.session))
        val found=Sql.rows(c,statement.text,statement.args*) { r =>
          val matched=matchable.filter(place => r.getBoolean(s"m${place+1}")).toSet
          ArchiveClauseHead(r.getObject("id",classOf[UUID]),Option(r.getString("last_timestamp")),matched,Option.when(matched.nonEmpty)(new java.math.BigDecimal(r.getString("flat"))))
        }
        ArchiveClauseMerge.sessions(pieces,found)
      }
      val remaining=position.fold(sessions)(cursor => sessions.filter(ArchiveClauseMerge.after(cursor)))
      val selected=remaining.take(query.limit)
      val next=if(remaining.size>query.limit) selected.lastOption.map(last => ArchivePaging.relevanceCursor(query,reader,searchRanking,last.score.toPlainString,last.lastTimestamp,last.id)) else None
      val shown=if(selected.isEmpty) Map.empty[UUID,ArchiveRow] else {
        Sql.exec(c,s"DECLARE $pageCursor NO SCROLL CURSOR FOR $pageRows",reader,reader,reader,selected.map(_.id.toString).mkString("{",",","}"))
        bounded.admit(Sql.one(c,s"FETCH FORWARD 1 FROM $pageCursor")(r => ReadSources.checked(r.getBigDecimal("page_bytes"))).getOrElse(throw DomainError("projection","archive search rows without their measure")))
        val rows=Sql.rows(c,s"FETCH FORWARD ${selected.size} FROM $pageCursor")(row)
        Sql.exec(c,s"CLOSE $pageCursor")
        rows.map(value => value.head.id -> value).toMap
      }
      // A row is matched in its published view where a piece of its session was found, else in the head's: only a
      // metadata value selected it.
      val page=selected.map { session =>
        val value=shown.getOrElse(session.id,throw DomainError("projection",s"the session ${session.id} of an archive search page has no row"))
        value.copy(matchedView=Some(if(session.pieces.isEmpty) value.head.view else value.publishedView.getOrElse(throw DomainError("projection","archive search piece without a published view"))))
      }
      // The items whose place is sought in a clause's piece are those the word match asks for (OperandWords.asked). A
      // clause of one item is asked for whole. Of the clauses of several items the store is asked once a search, in
      // one statement, when the first word place of such a clause is read; what it answers is not charged.
      val several=selected.flatMap(_.pieces.take(ArchiveSearchPolicy.maximumMatches)).filter(_.worded).map(_.clause).distinct.filter(place => clauses(place).items.size>1)
      lazy val wanted=OperandWords.asked(c,several.flatMap(place => clauses(place).items))
      def sought(place: Int): List[String] = { val items=clauses(place).items; if(items.size==1) items else items.filter(wanted) }
      val evidence=selected.zip(page).map((session,value) => ArchiveSearchEvidence(session.id,ArchiveSearchWitnesses.places(c,archive,reader,value,session.pieces,place => clauses(place).text,sought,bounded)))
      ArchiveSearchPolicy.result(ArchiveSearchResult(ArchiveResult(page,sessions.size.toLong,next,ArchiveTextScope.BoundedCandidateSets,Some(SearchPolicy.candidatesPerLeg),true),evidence))
    }
  }
  private[chronicle] def execute(c: Connection,reader: String,query: ArchiveQuery,parsed: ParsedArchiveExpression,vectors: List[ArchiveVector],materialization: Option[ReadMaterialization]): (ArchiveResult,List[PageRow]) = {
    ArchivePaging.page(query.limit)
    val bounded=parsed.mode!=SearchMode.Lexical && parsed.terms.nonEmpty
    if(parsed.mode!=SearchMode.Semantic && parsed.terms.nonEmpty)
      ArchiveSearchPolicy.configureLexical(c)
    // The stored form of the configured space's vectors comes with the check of the space's descriptor.
    val stored=Option.when(bounded) {
      val form=IndexProfiles.semantic(c,reader,archive,IndexProfileCatalog.current(config).preferred)
      SemanticLeg.configure(c,budget)
      form
    }
    val ranked=relevanceOrdered(query,parsed)
    val position=ArchivePaging.decode(query,reader,ranked,ranking).map(resolve(c,reader,query,_,materialization))
    val legs=if(bounded) parsed.terms.indices.toList else Nil
    // One count for all the terms at each cap: their visible set is the same.
    val counts=scala.collection.mutable.Map.empty[Int,Long]
    def visible(cap: Int): Long = counts.getOrElseUpdate(cap,visibleCount(c,reader,query,parsed,PostgresSearch.compared(stored),cap))
    def pageSql(passes: Map[Int,LegPass]): ArchiveSql = compile(reader,query,parsed,vectors,position,materialization.nonEmpty,stored,passes)
    def legRows(r: ResultSet): Map[Int,Long] = legs.map(index => index -> r.getLong(annRows(index))).toMap
    val literal=if(materialization.isEmpty) Nil else literalCandidates(parsed)
    val worded=materialization.nonEmpty && wordOperands(parsed).nonEmpty
    def decode(r: ResultSet): (Long,Option[PageRow]) = {
      val result=Option(r.getObject("id",classOf[UUID])).map { _ =>
        val refs=if(materialization.isEmpty) Nil else ArchiveSearchWitnesses.decode(Sql.json(r,"witnesses"))
        val positions=literal.flatMap(index => Option(r.getString(literalPositions(index))).map(value => index -> ArchiveSearchWitnesses.positions(Wire.parse(value)))).toMap
        val words=if(worded) ArchiveSearchWitnesses.words(Sql.json(r,wordWitnesses)) else Nil
        PageRow(row(r),Option(r.getString("sort_value")),if(ranked) Some(r.getString("relevance_value")) else None,refs,positions,words,r.getBoolean("indexing_allowed"))
      }
      (r.getLong("total"),result)
    }
    /** The page statement's executions, with the legs' rows of each. Under a required field (a top-level conjunct
      * without a text, [[ParsedArchiveExpression.candidateFilter]]; a field under OR is none) the terms' one
      * visible set is counted first, behind the gate ([[gatedCount]]): a set that the count found within the
      * bound of the limit that it applied is ranked exactly in one execution, and no pass through the vector index
      * is sent ([[SemanticLeg.counted]]); where that ranking returns fewer pieces of a term than it must, a
      * counted piece was not ranked, and the refusal says so ([[SemanticLeg.unrankedDetail]]), not that a scan of
      * the index ended early. A count that went to the exact bound's limit and found more is the
      * count that a leg gets after a short pass, taken before the pass: the legs go through the index with the
      * set's size known ([[SemanticLeg.counted]]). A count that stopped at the limit above the gate says that the
      * set is above `gatedScanChunks` and nothing of the exact bound, so it decides nothing more: the gate lets
      * the count before the walk stop early, and what follows a short walk is what follows it without a count
      * before it, the count against the exact bound and the exact ranking of a set within it
      * ([[SemanticLeg.complete]]). The count names the search rows before the lineages' segments; where the page
      * names the segments first, which it does where its first term has a word query, the lock statement of that
      * order is sent before the count ([[PostgresArchiveIndex.hybridLocks]]). Without a required field the legs
      * go through the index first, and are counted where they came back short ([[SemanticLeg.complete]]);
      * without a leg the page is sent once. */
    def completed[A](execute: Map[Int,LegPass] => A)(rows: A => Map[Int,Long]): A = {
      def walked: A = SemanticLeg.complete(c,budget,legs)(execute)(rows)((_,cap) => visible(cap))
      if(bounded && parsed.candidateFilter!=True) {
        if(wordQueries(parsed).contains(legs.head)) Sql.exec(c,PostgresArchiveIndex.hybridLocks)
        val (size,few)=gatedCount(c,reader,query,parsed,PostgresSearch.compared(stored))
        if(few) SemanticLeg.counted(c,budget,legs,size,budget.exactScanChunks,SemanticLeg.unrankedDetail)(visible)(execute)(rows)
        else if(size<=budget.gatedScanChunks) SemanticLeg.counted(c,budget,legs,size,budget.gatedScanChunks,SemanticLeg.unrankedDetail)(visible)(execute)(rows)
        else walked
      } else walked
    }
    val rows=materialization match {
      case None =>
        completed { passes => val sql=pageSql(passes); Sql.rows(c,sql.text,sql.args*)(r => (decode(r),legRows(r))) }(_.head._2).map(_._1)
      case Some(admission) =>
        // Keep the page in a transaction-local relation so witnesses and the count come from the same ANN execution.
        completed { passes =>
          val sql=pageSql(passes)
          Sql.exec(c,"DROP TABLE IF EXISTS pg_temp.ch_archive_search_page")
          Sql.exec(c,"CREATE TEMP TABLE ch_archive_search_page ON COMMIT DROP AS "+sql.text,sql.args*)
          if(legs.isEmpty) Map.empty[Int,Long] else Sql.one(c,s"SELECT ${legs.map(annRows).mkString(",")} FROM ch_archive_search_page LIMIT 1")(legRows).get
        }(identity)
        // The literal positions are bounded by construction (at most maximumMatches per row and operand), checked here
        // before any is decoded, and not charged: the page admits the bytes it admitted before they existed (nor are the
        // semantic legs' row counts, which only SemanticLeg reads).
        val positions=literal.map(literalPositions)
        val uncharged=List("indexing_allowed")++positions++legs.map(annRows)
        val charged=uncharged.map(column => s"'$column'").mkString("(to_jsonb(p)-ARRAY[",",","]::text[])")
        val longest=if(positions.isEmpty) "0" else positions.map(column => s"coalesce(jsonb_array_length($column),0)").mkString("greatest(",",",")")
        val (bytes,listed)=Sql.one(c,s"SELECT coalesce(sum(octet_length(convert_to($charged::text,'UTF8'))::numeric),0),coalesce(max($longest),0) FROM ch_archive_search_page p")(r => (ReadSources.checked(r.getBigDecimal(1)),r.getInt(2))).get
        Check(listed<=ArchiveSearchPolicy.maximumMatches,"projection","invalid archive literal positions")
        admission.admit(bytes)
        Sql.rows(c,"SELECT * FROM ch_archive_search_page ORDER BY "+(if(ranked) "relevance DESC," else "")+"sort_key "+(if(ranked || query.direction==SortDirection.Desc) "DESC" else "ASC")+" NULLS LAST,id")(decode)
    }
    val page=rows.flatMap(_._2)
    val values=page.take(query.limit)
    val next=if(page.size>query.limit) values.lastOption.map { row =>
      row.relevanceScore match {
        case Some(score) => ArchivePaging.relevanceCursor(query,reader,ranking,score,row.key,row.value.head.id)
        case None => ArchivePaging.cursor(query,reader,row.key,row.value.head.id,row.value.head.view.revision)
      }
    } else None
    (ArchiveResult(values.map(_.value),rows.head._1,next,if(bounded) ArchiveTextScope.BoundedCandidateSets else ArchiveTextScope.ExactLexical,if(bounded) Some(SearchPolicy.candidatesPerLeg) else None,ranked),values)
  }
}
