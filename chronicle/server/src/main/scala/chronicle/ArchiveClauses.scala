package chronicle

import chronicle.api.ArchiveQuery

/** One of the OR-ed parts an Archive expression is searched by. `texts`: the positive terms in typed order, each once.
  * `excluded`: the negated terms. `filter`: a formula of fields alone (`True`: none). */
final case class ArchiveClause(texts: List[TextTerm], excluded: Set[TextTerm], filter: ArchiveExpression) {
  /** What is embedded for the clause and shown as its operand: the texts of `texts` joined by one space. */
  def text: String = ""
  /** Every item of every text, in order, each once. */
  def items: List[String] = Nil
}

/** How a request of the Search view is answered: by its clauses, each searched once, or by the statements of the
  * whole expression. */
enum ClauseRoute {
  case Clauses(clauses: List[ArchiveClause])
  case Statements
}

object ArchiveClauses {
  /** The most clauses a node of an expression may have. */
  val maximum=16
  /** The most characters of a clause's text: the bound of a term's text (ExpressionSyntax), in the same measure. */
  val maximumTextCharacters=2048

  /** The clauses of an expression, in order; none where a node of it has more than [[maximum]]. */
  def of(parsed: ParsedArchiveExpression): Option[List[ArchiveClause]] = None

  def route(query: ArchiveQuery, parsed: ParsedArchiveExpression): ClauseRoute = ClauseRoute.Statements
}
