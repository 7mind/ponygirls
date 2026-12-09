package ponygirls.retrieval.postgres

import ponygirls.retrieval.lexical.*
import scala.collection.mutable

/** Lower the compiler's predicate AND its credit expression to bound data. Instructions are (op, operand count,
  * operands...); register operands address an earlier instruction by its one-based word offset. Only the small
  * fixed set of statement shapes below reaches SQL. The matching and arithmetic primitives live in migration 6. */
private[postgres] final class LexicalProgram(plan: LexPlan) {
  import Jdbc.*
  private val terms=mutable.LinkedHashMap.empty[Term,Int]
  private def slot(t: Term): Int = terms.getOrElseUpdate(t,terms.size+1)
  private val code=mutable.ArrayBuffer.empty[Long]
  private enum Op(val tag: Int) {
    case Constant extends Op(1); case Frequency extends Op(2); case Phrase extends Op(3)
    case All extends Op(4); case Any extends Op(5); case Not extends Op(6)
    case Choose extends Op(7); case Sum extends Op(8); case Max extends Op(9); case Result extends Op(10)
  }
  private def emit(op: Op, args: Long*): Long = {
    val address=code.size+1; code+=op.tag.toLong; code+=args.length.toLong; code++=args; address.toLong
  }
  private val atoms=mutable.Map.empty[Atom,Long]
  private def atom(a: Atom): Long = atoms.getOrElseUpdate(a,a match {
    case Atom.Word(t) => emit(Op.Frequency,slot(t)) // nonzero iff present
    case Atom.Phrase(at) => emit(Op.Phrase,at.flatMap((delta,t) => Vector(delta.toLong,slot(t).toLong))*)
  })
  private val choices=mutable.Map.empty[Choice,Long]
  private val clauses=plan.predicate match { case Predicate.AnyOf(cs) => cs; case _ => Vector.empty }
  val positive: Boolean = clauses.exists(_.positive.nonEmpty)
  private val satisfied=clauses.zipWithIndex.map { (c,ci) =>
    val required=c.positive.zipWithIndex.map { (item,ii) =>
      val spells=item.spellings.map(atom)
      spells.indices.foreach { si => choices.update(Choice(ci,ii,si),if(si==0) spells(si) else
        emit(Op.All,spells(si),emit(Op.Not,emit(Op.Any,spells.take(si)*)))) }
      emit(Op.Any,spells*)
    }
    val forbidden=c.forbidden.map(item => emit(Op.Not,emit(Op.Any,item.spellings.map(atom)*)))
    emit(Op.All,(required++forbidden)*)
  }
  private def credit(c: Credit): Long = c match {
    case Credit.Const(n) => emit(Op.Constant,n)
    case Credit.Frequency(t) => emit(Op.Frequency,slot(t))
    case Credit.Sum(cs) => emit(Op.Sum,cs.map(credit)*)
    case Credit.Max(cs) => emit(Op.Max,cs.map(credit)*)
    case Credit.If(cond,yes,no) =>
      val test=cond match {
        case CreditTest.Satisfied(i) => satisfied(i)
        case CreditTest.AnySelected(xs) => emit(Op.Any,xs.map(choices)*)
      }
      emit(Op.Choose,test,credit(yes),credit(no))
  }
  if(clauses.nonEmpty) emit(Op.Result,emit(Op.Any,satisfied*),credit(plan.credit))
  val evaluation: RetrievalPlan = plan.predicate match {
    case Predicate.ListChunks => RetrievalPlan("0::bigint",Nil)
    case Predicate.NoChunks => RetrievalPlan("NULL::bigint",Nil)
    case Predicate.AnyOf(_) => RetrievalPlan("pony_retrieval_lex_evaluate(ch.terms,ch.frequencies,ch.plain_starts,ch.plain_places,ch.parts_starts,ch.parts_places,?,?)",
      List(BytesArray(terms.keysIterator.map(t => bytes(t.text)).toVector),Longs(code.toVector)))
  }
  /** Necessary, not sufficient. For a conjunction require all mandatory keys; for disjoint branches require at
    * least one branch's anchor. A branch without a mandatory term disables narrowing, never negate a hash hit. */
  val narrow: RetrievalPlan = {
    def mandatory(item: Item): Set[Term] = item.spellings.map(_.terms.toSet).reduce(_ intersect _)
    val required=clauses.map(_.positive.flatMap(mandatory).distinct)
    if(plan.predicate==Predicate.NoChunks) RetrievalPlan("false",Nil)
    else if(required.isEmpty || required.exists(_.isEmpty)) RetrievalPlan("true",Nil)
    else {
      val common=required.map(_.toSet).reduce(_ intersect _)
      val (op,ts)=if(common.nonEmpty) ("@>",common.toVector.sorted) else ("&&",required.map(_.head).distinct)
      val indexed=RetrievalPlan(s"ch.lex_keys $op ?::bytea[]",List(BytesArray(ts.map(_.prefilterKey))))
      if(required.size==1) indexed else {
        // Vary the data, not the statement: recheck the full necessary key set of at least one branch.
        val keys=required.flatten.map(_.prefilterKey)
        val bounds=required.scanLeft(1)((start,branch) => start+branch.size)
        RetrievalPlan(indexed.sql+" AND EXISTS(SELECT 1 FROM unnest(?::int[],?::int[]) b(lo,hi) WHERE ch.lex_keys @> (?::bytea[])[b.lo:b.hi])",
          indexed.args++List(Ints(bounds.init),Ints(bounds.tail.map(_-1)),BytesArray(keys)))
      }
    }
  }
}
