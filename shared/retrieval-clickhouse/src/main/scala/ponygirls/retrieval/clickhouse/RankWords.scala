package ponygirls.retrieval.clickhouse

import ponygirls.clickhouse.Parameter
import ponygirls.retrieval.lexical.*
import scala.collection.mutable

/** Compile the already prepared rule into a topological program. ClickHouse evaluates it against the exact
  * persisted postings (the digests in term_keys are only a search hint, never a membership predicate). */
private[clickhouse] object RankWords {
  private enum Op { case Const, Frequency, Phrase, Present, First, All, NoneOf, Any, Is, Sum, Max, If }
  private val Offset = 1L << Integer.SIZE

  final case class Program(matched: Int, credit: Int, veto: Int, needsPostings: Boolean, sql: String, parameters: List[(String, Parameter)])

  def compile(plan: Option[LexPlan], exclusions: Vector[TermPlan], score: Boolean): Program = {
    import Op.*
    val terms = mutable.LinkedHashMap.empty[Term, Int]
    val steps = mutable.LinkedHashMap.empty[Vector[Long], Int]
    def slot(op: Op, args: Long*): Int = steps.getOrElseUpdate(op.ordinal.toLong +: args.toVector, steps.size + 1)
    def refs(op: Op, args: IterableOnce[Int]): Int = slot(op, args.iterator.map(_.toLong).toSeq*)
    def term(t: Term): Long = terms.getOrElseUpdate(t, terms.size + 1).toLong
    def atom(a: Atom): Int = a match {
      case Atom.Word(t) => slot(Present, term(t))
      case Atom.Phrase(at) => slot(Phrase, at.iterator.flatMap((delta, t) => Iterator(term(t), delta.toLong)).toSeq*)
    }
    def predicate(p: Predicate): (Int, Vector[(Int, Vector[Int])]) = p match {
      case Predicate.ListChunks => (slot(Const, 1L), Vector.empty)
      case Predicate.NoChunks => (slot(Const, 0L), Vector.empty)
      case Predicate.AnyOf(clauses) =>
        val checked = clauses.map { clause =>
          val picks = clause.positive.map(item => refs(First, item.spellings.map(atom)))
          val positive = refs(All, picks)
          val absent = refs(NoneOf, clause.forbidden.iterator.flatMap(_.spellings.iterator.map(atom)))
          (slot(All, positive.toLong, absent.toLong), picks)
        }
        (refs(Any, checked.map(_._1)), checked)
    }
    val (matched, branches) = predicate(plan.fold(Predicate.NoChunks)(_.predicate))
    def credit(c: Credit): Int = c match {
      case Credit.Const(n) => slot(Const, n)
      case Credit.Frequency(t) => slot(Frequency, term(t))
      case Credit.Sum(cs) => refs(Sum, cs.map(credit))
      case Credit.Max(cs) => refs(Max, cs.map(credit))
      case Credit.If(test, yes, no) =>
        val cond = test match {
          case CreditTest.Satisfied(i) => branches(i)._1
          case CreditTest.AnySelected(choices) => refs(Any, choices.map(c => slot(Is, branches(c.clause)._2(c.item).toLong, c.spelling.toLong + 1L)))
        }
        slot(If, cond.toLong, credit(yes).toLong, credit(no).toLong)
    }
    val points = if (score) plan.fold(slot(Const, 0L))(p => credit(p.credit)) else slot(Const, 0L)
    val veto = refs(Any, exclusions.iterator.filter(_.plan.effective).map(p => predicate(p.plan.predicate)._1))
    val parameters = new ScopeParameters("rank_word")
    val text = terms.keysIterator.map(t => Names.base64(t.text)).mkString(",")
    val packed = steps.keysIterator.map(_.mkString("[", ",", "]")).mkString("[", ",", "]")
    val sql = s"""arrayMap(t -> base64URLDecode(t), splitByChar(',', ${parameters.literal(text)})) AS query_terms,
      |  JSONExtract(${parameters.literal(packed)}, 'Array(Array(Int64))') AS query_ops,
      |  (ts, data) -> arrayFold((off, t) -> arrayPushBack(off,
      |    off[-1] + 3 + data[off[-1] + 1] + data[off[-1] + 2 + data[off[-1] + 1]]), ts, [toUInt64(1)]) AS offsets,
      |  (off, data, parts) -> if(off = 0, emptyArrayUInt64(),
      |    if(parts, arraySlice(data, off + 3 + data[off + 1], data[off + 2 + data[off + 1]]),
      |      arraySlice(data, off + 2, data[off + 1]))) AS positions,
      |  (args, off, data, parts) -> arrayExists(p -> arrayAll(i ->
      |    modulo(p, $Offset) + toUInt64(args[i + 1]) < $Offset AND
      |    has(positions(off[args[i]], data, parts), p + toUInt64(args[i + 1])),
      |    range(toUInt64(1), length(args) + 1, toUInt64(2))), positions(off[args[1]], data, parts)) AS phrase,
      |  (ts, off) -> arrayMap(t -> off[indexOf(ts, t)], query_terms) AS term_offsets,
      |  (off, data) -> arrayFold((r, op) -> arrayPushBack(r, toInt64(multiIf(
      |    op[1] = ${Const.ordinal}, op[2],
      |    op[1] = ${Frequency.ordinal}, data[off[op[2]]],
      |    op[1] = ${Phrase.ordinal}, phrase(arraySlice(op, 2), off, data, 0) OR phrase(arraySlice(op, 2), off, data, 1),
      |    op[1] = ${Present.ordinal}, off[op[2]] != 0,
      |    op[1] = ${First.ordinal}, arrayFirstIndex(i -> r[i] != 0, arraySlice(op, 2)),
      |    op[1] = ${All.ordinal}, arrayAll(i -> r[i] != 0, arraySlice(op, 2)),
      |    op[1] = ${NoneOf.ordinal}, NOT arrayExists(i -> r[i] != 0, arraySlice(op, 2)),
      |    op[1] = ${Any.ordinal}, arrayExists(i -> r[i] != 0, arraySlice(op, 2)),
      |    op[1] = ${Is.ordinal}, r[op[2]] = op[3],
      |    op[1] = ${Sum.ordinal}, arraySum(i -> r[i], arraySlice(op, 2)),
      |    op[1] = ${Max.ordinal}, arrayMax(arrayMap(i -> r[i], arraySlice(op, 2))),
      |    if(r[op[2]] != 0, r[op[3]], r[op[4]])))), query_ops, emptyArrayInt64()) AS word_ops""".stripMargin
    Program(matched, points, veto, terms.nonEmpty, sql, parameters.result())
  }
}
