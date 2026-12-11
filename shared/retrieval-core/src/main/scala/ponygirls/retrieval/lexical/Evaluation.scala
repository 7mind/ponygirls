package ponygirls.retrieval.lexical

import scala.collection.mutable
import ponygirls.retrieval.RetrievalChecks

private[lexical] final class Evaluation(plan: LexPlan, doc: LexDoc) {
  RetrievalChecks(plan.rule==RuleIdentity.id && doc.rule==plan.rule,"unavailable","lexical rule mismatch: rebuild required")
  private def contains(positions: Vector[Position], segment: Int, ordinal: Long): Boolean = {
    var lo=0; var hi=positions.length
    while(lo<hi) {
      val mid=lo+(hi-lo)/2; val p=positions(mid)
      if(p.segment<segment || (p.segment==segment && p.ordinal<ordinal)) lo=mid+1 else hi=mid
    }
    lo<positions.length && positions(lo).segment==segment && positions(lo).ordinal.toLong==ordinal
  }
  private val memo=mutable.Map.empty[Atom,Boolean]
  private def holds(atom: Atom): Boolean = memo.getOrElseUpdate(atom,atom match {
    case Atom.Word(t) => doc.dictionary.contains(t)
    case Atom.Phrase(at) =>
      val lists=at.flatMap((delta,t) => doc.dictionary.get(t).map(delta -> _))
      lists.length==at.length && Stream.values.exists { stream =>
        val positions=lists.map((delta,p) => delta -> p.positions(stream))
        val (anchor,starts)=positions.minBy(_._2.length)
        starts.exists(p => positions.forall((delta,ps) => contains(ps,p.segment,p.ordinal.toLong-anchor+delta)))
      }
  })
  private final class Branch(clause: Clause) {
    lazy val selected=clause.positive.map(_.spellings.indexWhere(holds))
    lazy val satisfied=selected.forall(_>=0) && !clause.forbidden.exists(_.spellings.exists(holds))
  }
  private lazy val branches=plan.predicate match {
    case Predicate.AnyOf(cs) => cs.map(new Branch(_))
    case _ => Vector.empty
  }
  def matches: Boolean = plan.predicate match {
    case Predicate.ListChunks => true
    case Predicate.NoChunks => false
    case Predicate.AnyOf(_) => branches.exists(_.satisfied)
  }
  private def test(condition: CreditTest): Boolean = condition match {
    case CreditTest.Satisfied(i) => branches(i).satisfied
    case CreditTest.AnySelected(choices) => choices.exists(c => branches(c.clause).selected(c.item)==c.spelling)
  }
  private def credit(c: Credit): Long = c match {
    case Credit.Const(n) => n
    case Credit.Frequency(t) => doc.dictionary.get(t).fold(0L)(_.frequency)
    case Credit.Max(terms) => terms.iterator.map(credit).max
    case Credit.Sum(terms) => terms.foldLeft(0L)((n,term) => Math.addExact(n,credit(term)))
    case Credit.If(cond,yes,no) => credit(if(test(cond)) yes else no)
  }
  def result: Option[Long] = Option.when(matches)(credit(plan.credit))
}
