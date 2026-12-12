package ponygirls.retrieval.lexical

private[lexical] object Compiler {
  private def item(text: String, inferParts: Boolean): Option[Item] = {
    def spelling(words: Vector[String], allowStops: Boolean): Option[Atom] = {
      val at=words.zipWithIndex.flatMap((w,i) => Analysis.retained(w).map(i -> _))
      if(at.isEmpty || (!allowStops && at.size!=words.size)) None
      else if(at.size==1) Some(Atom.Word(at.head._2))
      else Some(Atom.Phrase(at.map((i,t) => (i-at.head._1,t))))
    }
    val plain=Words.tokens(text,Stream.Plain).map(_.text)
    val first=spelling(plain,true)
    val second=if(inferParts) {
      val parts=Words.tokens(text,Stream.Parts).map(_.text)
      if(parts!=plain) spelling(parts,false) else None
    } else None
    val spellings=(first++second).toVector.distinct
    Option.when(spellings.nonEmpty)(Item(spellings))
  }
  private val zero=Credit.Const(0L)
  private def plan(predicate: Predicate): LexPlan = {
    val credit=predicate match {
      case Predicate.AnyOf(clauses) => Credit.Max(clauses.zipWithIndex.map { (c,ci) =>
        val mentions=for {
          (item,ii) <- c.positive.zipWithIndex
          (atom,si) <- item.spellings.zipWithIndex
          term <- atom.terms.distinct
        } yield term -> Choice(ci,ii,si)
        val values=mentions.groupMap(_._1)(_._2).toVector.sortBy(_._1).map { (term,choices) =>
          Credit.If(CreditTest.AnySelected(choices),Credit.Frequency(term),zero)
        }
        Credit.If(CreditTest.Satisfied(ci),Credit.Sum(values),zero)
      })
      case _ => zero
    }
    LexPlan(RuleIdentity.id,predicate,credit)
  }
  def term(items: IndexedSeq[String]): TermPlan = {
    val kept=items.iterator.zipWithIndex.flatMap((s,i) => item(s,true).map(AskedItem(i,s) -> _)).toVector
    TermPlan(plan(if(kept.isEmpty) Predicate.NoChunks else Predicate.AnyOf(Vector(Clause(kept.map(_._2),Vector.empty)))),kept.map(_._1))
  }
  private def space(c: Char): Boolean = c==' ' || (c>='\t' && c<='\r')
  private val or=Set("or","Or","oR","OR")
  def web(text: String): LexPlan = {
    if(text.isEmpty) return plan(Predicate.ListChunks)
    val clauses=Vector.newBuilder[Clause]
    val positive=Vector.newBuilder[Item]; val forbidden=Vector.newBuilder[Item]
    def finish(): Unit = {
      val c=Clause(positive.result(),forbidden.result())
      if(c.positive.nonEmpty || c.forbidden.nonEmpty) clauses+=c
      positive.clear(); forbidden.clear()
    }
    var i=0
    while(i<text.length) {
      if(space(text(i))) i+=1 else {
        val start=i
        while(i<text.length && text(i)=='-') i+=1
        val negative=i!=start
        val quoted=i<text.length && text(i)=='"'
        val body=if(quoted) {
          i+=1; val from=i; val close=text.indexOf('"',i)
          i=if(close<0) text.length else close+1
          text.substring(from,if(close<0) i else close)
        } else {
          val from=i
          while(i<text.length && !space(text(i)) && text(i)!='"') i+=1
          text.substring(from,i)
        }
        if(!negative && !quoted && or(body)) finish()
        else item(body,false).foreach(it => if(negative) forbidden+=it else positive+=it)
      }
    }
    finish(); val cs=clauses.result()
    plan(if(cs.isEmpty) Predicate.NoChunks else Predicate.AnyOf(cs))
  }
}
