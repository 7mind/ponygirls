package haystack.query

import java.nio.charset.StandardCharsets.UTF_8
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import scala.util.control.NonFatal
import ponygirls.losslessjson.LosslessJson as J
import ponygirls.retrieval.{RetrievalMode, UnavailableReason}
import haystack.domain.QualifiedId

/** The order of an answer: by relevance, or by a column as `search` orders. */
sealed trait FindOrder
object FindOrder {
  case object Relevance extends FindOrder
  final case class Column(sort: SearchSort) extends FindOrder
  /** By relevance exactly when the request prefers it and the query has a search text. */
  def of(sort: SearchSort, preferRelevance: Boolean, texts: Boolean): FindOrder = if (preferRelevance && texts) Relevance else Column(sort)
}
/** The place of a record in an order: what a page continues after. */
sealed trait FindPosition
object FindPosition {
  final case class Column(position: SearchPosition) extends FindPosition
  final case class Relevance(score: BigDecimal, modifiedAt: Instant, project: String, item: String) extends FindPosition
  /** Relevance order: the higher score first, then the later modification, then the key, project and then item, each by
    * its UTF-8 bytes. */
  def compareRelevance(a: Relevance, b: Relevance): Int = {
    val score = b.score.compare(a.score)
    val time = if (score != 0) score else b.modifiedAt.compareTo(a.modifiedAt)
    val project = if (time != 0) time else Search.compareSearchText(a.project, b.project)
    Integer.signum(if (project != 0) project else Search.compareSearchText(a.item, b.item))
  }
}
/** What a cursor is bound to beside the page it continues: the request's members and, of its query, whether it has
  * search text and which mode its directive asks for. */
final case class CursorScope(query: String, limit: Int, sort: SearchSort, preferRelevance: Boolean, texts: Boolean, directive: Option[RetrievalMode]) {
  def order: FindOrder = FindOrder.of(sort, preferRelevance, texts)
}
/** What answered a page: the mode (none for a query without search text) and, for a defaulted lexical answer, why
  * hybrid was not served. */
final case class Answered(mode: Option[RetrievalMode], reason: Option[UnavailableReason])

/** The cursors of `find`: the unpadded base64url form of a JSON array of strings,
  * `[Version, fingerprint, mode, reason, "column", project, item, value]` or
  * `[Version, fingerprint, mode, reason, "relevance", project, item, score, modifiedAt]`. A cursor binds the exact
  * query, the limit, the column order, the relevance preference, the kind of order, the mode that answered and the
  * reason of a defaulted lexical answer. */
object FindCursor {
  val Version = "haystack-find-v1"
  private val ColumnKind = "column"
  private val RelevanceKind = "relevance"
  private val ColumnLength = 8
  private val RelevanceLength = 9
  private val ScoreShape = s"(0|[1-9][0-9]*)\\.[0-9]{${Score.Scale}}"
  private val modeNames = Vector(RetrievalMode.Lexical -> "lexical", RetrievalMode.Semantic -> "semantic", RetrievalMode.Hybrid -> "hybrid")

  private def kind(order: FindOrder): String = order match {
    case FindOrder.Relevance => RelevanceKind
    case _: FindOrder.Column => ColumnKind
  }
  private def modeName(mode: Option[RetrievalMode]): String = mode.fold("")(held => modeNames.collectFirst { case (`held`, name) => name }.get)
  private def reasonName(reason: Option[UnavailableReason]): String = reason.fold("")(_.id)
  /** Whether a page of a query of this scope can have been answered so. */
  private def possible(scope: CursorScope, answered: Answered): Boolean = (scope.texts, answered.mode, scope.directive) match {
    case (false, mode, _) => mode.isEmpty && answered.reason.isEmpty
    case (true, None, _) => false
    case (true, Some(mode), Some(asked)) => mode == asked && answered.reason.isEmpty
    case (true, Some(RetrievalMode.Hybrid), None) => answered.reason.isEmpty
    case (true, Some(RetrievalMode.Lexical), None) => answered.reason.nonEmpty
    case (true, Some(RetrievalMode.Semantic), None) => false
  }
  private def fingerprint(scope: CursorScope, answered: Answered): String = {
    val text = Vector(Search.quote(Version), Search.quote(scope.query), scope.limit.toString, Search.quote(scope.sort.field), Search.quote(scope.sort.direction),
      scope.preferRelevance.toString, Search.quote(kind(scope.order)), Search.quote(modeName(answered.mode)), Search.quote(reasonName(answered.reason))).mkString("[", ",", "]")
    MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)).map(b => f"${b & 255}%02x").mkString
  }

  /** The cursor after `last`, the last record of a page of `scope` that `answered` describes. */
  def encode(scope: CursorScope, answered: Answered, last: FindPosition): String = {
    require(possible(scope, answered), "no page of this query is answered so")
    val position = (scope.order, last) match {
      case (_: FindOrder.Column, FindPosition.Column(at)) => Vector(at.project, at.item, at.value)
      case (FindOrder.Relevance, at: FindPosition.Relevance) => Vector(at.project, at.item, Score.text(at.score), at.modifiedAt.toString)
      case _ => throw new IllegalArgumentException("the position is not of the order of the request")
    }
    val text = (Vector(Version, fingerprint(scope, answered), modeName(answered.mode), reasonName(answered.reason), kind(scope.order)) ++ position).map(Search.quote).mkString("[", ",", "]")
    Base64.getUrlEncoder.withoutPadding.encodeToString(text.getBytes(UTF_8))
  }

  /** What answered the page the cursor ends, and the position it continues after; `InvalidCursor` for anything that
    * is no cursor of `scope`. */
  def decode(cursor: String, scope: CursorScope): (Answered, FindPosition) = {
    def bad(): Nothing = throw new InvalidCursor()
    try {
      if (cursor == null || cursor.isEmpty || cursor.length > Search.CursorMaxChars || !cursor.matches("[A-Za-z0-9_-]+")) bad()
      val bytes = Base64.getUrlDecoder.decode(cursor)
      if (Base64.getUrlEncoder.withoutPadding.encodeToString(bytes) != cursor) bad()
      val length = scope.order match {
        case FindOrder.Relevance => RelevanceLength
        case _: FindOrder.Column => ColumnLength
      }
      val values = J.parseUtf8(bytes, J.StandardLimits).toOption.getOrElse(bad()) match {
        case a: J.Arr if a.values.length == length => a.values.map { case s: J.Str => s.value; case _ => bad() }
        case _ => bad()
      }
      if (values(0) != Version || values(4) != kind(scope.order)) bad()
      val mode = if (values(2).isEmpty) None else Some(modeNames.collectFirst { case (held, name) if name == values(2) => held }.getOrElse(bad()))
      val reason = if (values(3).isEmpty) None else Some(UnavailableReason.values.find(_.id == values(3)).getOrElse(bad()))
      val answered = Answered(mode, reason)
      if (!possible(scope, answered) || values(1) != fingerprint(scope, answered)) bad()
      val position = scope.order match {
        case FindOrder.Column(sort) =>
          val at = SearchPosition(values(5), values(6), values(7))
          Search.checkPosition(at, sort)
          FindPosition.Column(at)
        case FindOrder.Relevance =>
          QualifiedId.encodeComponent(values(5)); QualifiedId.encodeComponent(values(6))
          if (!values(7).matches(ScoreShape) || !Search.cursorInstant(values(8))) bad()
          FindPosition.Relevance(BigDecimal(new java.math.BigDecimal(values(7))), Instant.parse(values(8)), values(5), values(6))
      }
      (answered, position)
    } catch { case _: InvalidCursor => bad(); case NonFatal(_) => bad() }
  }
}
