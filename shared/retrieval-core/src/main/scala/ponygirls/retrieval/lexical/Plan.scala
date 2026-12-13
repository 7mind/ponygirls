package ponygirls.retrieval.lexical

enum Atom {
  case Word(term: Term)
  case Phrase(at: Vector[(Int,Term)])
  def terms: Vector[Term] = this match {
    case Word(t) => Vector(t)
    case Phrase(at) => at.map(_._2)
  }
}
/** Spellings are ordered: the first match supplies the terms for credit. */
final case class Item(spellings: Vector[Atom])
final case class Clause(positive: Vector[Item], forbidden: Vector[Item])
enum Predicate {
  case ListChunks, NoChunks
  case AnyOf(clauses: Vector[Clause])
}
final case class Choice(clause: Int, item: Int, spelling: Int)
enum CreditTest {
  case Satisfied(clause: Int)
  case AnySelected(choices: Vector[Choice])
}
enum Credit {
  case Const(value: Long)
  case Frequency(term: Term)
  case Sum(values: Vector[Credit])
  case If(test: CreditTest, yes: Credit, no: Credit)
  case Max(values: Vector[Credit])
}
final case class LexPlan(rule: RuleId, predicate: Predicate, credit: Credit) {
  def effective: Boolean = predicate match {
    case Predicate.AnyOf(_) => true
    case _ => false
  }
}
final case class AskedItem(index: Int, text: String)
final case class TermPlan(plan: LexPlan, askedItems: Vector[AskedItem])
