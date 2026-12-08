package chronicle

import chronicle.api.{ArchiveQuery, SearchMode}

/** One of the OR-ed parts an Archive expression is searched by. `texts`: the positive terms in typed order, each once.
  * `excluded`: the negated terms. `filter`: a formula of fields alone (`True`: none). */
final case class ArchiveClause(texts: List[TextTerm], excluded: Set[TextTerm], filter: ArchiveExpression) {
  Check(texts.distinct==texts && !filter.containsText,"internal","invalid archive clause")
  /** What is embedded for the clause and shown as its operand: the texts of `texts` joined by one space. */
  def text: String = texts.map(_.text).mkString(" ")
  /** Every item of every text, in order, each once. */
  def items: List[String] = texts.flatMap(_.items).distinct
}

/** How a request of the Search view is answered: by its clauses, each searched once, or by the statements of the
  * whole expression. */
enum ClauseRoute {
  case Clauses(clauses: List[ArchiveClause])
  case Statements
}

object ArchiveClauses {
  import ArchiveExpression.{And, Field, Not, Or, Text, True}

  /** The most clauses a node of an expression may have. */
  val maximum=16
  /** The most characters of a clause's text: the bound of a term's text (ExpressionSyntax), in the same measure. */
  val maximumTextCharacters=2048

  /** The clauses of an expression, in order; none where a node of it has more than [[maximum]]. Terms are told apart
    * by their items ([[TextTerm.name]]). */
  def of(parsed: ParsedArchiveExpression): Option[List[ArchiveClause]] = {
    def term(name: String): TextTerm = parsed.terms(parsed.termIndex(name))
    def leaf(texts: List[TextTerm], excluded: Set[TextTerm], filter: ArchiveExpression): Option[List[ArchiveClause]] =
      Some(List(ArchiveClause(texts,excluded,filter)))
    // `negated`: the node stands under an odd number of NOTs, so its AND is an OR of negations and its OR an AND.
    def clauses(node: ArchiveExpression, negated: Boolean): Option[List[ArchiveClause]] = node match {
      case True =>
        Check(!negated,"internal","negated empty archive expression")
        leaf(Nil,Set.empty,True)
      case Text(name) => if(negated) leaf(Nil,Set(term(name)),True) else leaf(List(term(name)),Set.empty,True)
      case field @ Field(_) => leaf(Nil,Set.empty,if(negated) Not(field) else field)
      case Not(nested) => clauses(nested,!negated)
      case And(left,right) => joined(left,right,negated,conjunction= !negated)
      case Or(left,right) => joined(left,right,negated,conjunction=negated)
    }
    def joined(left: ArchiveExpression, right: ArchiveExpression, negated: Boolean, conjunction: Boolean): Option[List[ArchiveClause]] =
      for {
        first <- clauses(left,negated)
        second <- clauses(right,negated)
        result=reduced(if(conjunction) pairs(first,second) else first++second)
        if result.size<=maximum
      } yield result
    clauses(parsed.expression,negated=false)
  }

  /** `Clauses` exactly when the mode is Semantic or Hybrid, the request prefers relevance, the expression has clauses
    * ([[of]]), every clause has a text and no clause's text has more than [[maximumTextCharacters]] characters. */
  def route(query: ArchiveQuery, parsed: ParsedArchiveExpression): ClauseRoute =
    if((parsed.mode==SearchMode.Semantic || parsed.mode==SearchMode.Hybrid) && query.preferRelevance)
      of(parsed).filter(_.forall(clause => clause.texts.nonEmpty && clause.text.length<=maximumTextCharacters)).fold(ClauseRoute.Statements)(ClauseRoute.Clauses(_))
    else ClauseRoute.Statements

  /** Every pair of a left and a right clause, the left ones first: the texts of the left and then those of the right
    * that are not among them. */
  private def pairs(left: List[ArchiveClause], right: List[ArchiveClause]): List[ArchiveClause] =
    for(first <- left; second <- right)
      yield ArchiveClause(first.texts++second.texts.filterNot(first.texts.contains),first.excluded++second.excluded,both(first.filter,second.filter))

  /** Without the clauses that ask for a term and exclude it; clauses of equal texts and exclusions are one, where
    * the first of them stood, with the OR of their filters. */
  private def reduced(clauses: List[ArchiveClause]): List[ArchiveClause] = {
    val kept=clauses.filterNot(clause => clause.texts.exists(clause.excluded))
    kept.map(clause => (clause.texts,clause.excluded)).distinct.map { (texts,excluded) =>
      ArchiveClause(texts,excluded,kept.collect { case clause if clause.texts==texts && clause.excluded==excluded => clause.filter }.reduceLeft(either))
    }
  }

  private def both(left: ArchiveExpression, right: ArchiveExpression): ArchiveExpression = (left,right) match {
    case (True,_) => right
    case (_,True) => left
    case _ => And(left,right)
  }
  private def either(left: ArchiveExpression, right: ArchiveExpression): ArchiveExpression =
    if(left==True || right==True) True else Or(left,right)
}
