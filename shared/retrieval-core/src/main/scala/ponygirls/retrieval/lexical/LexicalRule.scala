package ponygirls.retrieval.lexical

/** Pure release rule. Port admission, authorization, generation selection and embedding stay with the caller. */
object LexicalRule {
  lazy val id: RuleId = RuleIdentity.id
  private[retrieval] def fold(text: String): String = Words.fold(text)
  def analyze(segments: IndexedSeq[String]): LexDoc = Analysis.analyze(segments,id)
  def compileWeb(text: String): LexPlan = Compiler.web(text)
  def compileTerm(items: IndexedSeq[String]): TermPlan = Compiler.term(items)
  def evaluate(plan: LexPlan, doc: LexDoc): Option[Long] = new Evaluation(plan,doc).result
  def evaluate(term: TermPlan, doc: LexDoc): Option[Long] = evaluate(term.plan,doc)
  def matches(plan: LexPlan, doc: LexDoc): Boolean = new Evaluation(plan,doc).matches
  def matches(term: TermPlan, doc: LexDoc): Boolean = matches(term.plan,doc)
  def place(text: String, item: String): Option[ByteSpan] = Words.place(text,item)

  /** None means show the whole piece. Only call for the already chosen piece, with its pinned body. */
  def witness(term: TermPlan, body: String, sourceStart: Long): Option[ByteSpan] = {
    require(sourceStart>=0)
    term.askedItems.iterator.flatMap(item => place(body,item.text)).nextOption().map { span =>
      ByteSpan(Math.addExact(sourceStart,span.start),Math.addExact(sourceStart,span.end))
    }
  }

  /** After union, before numbering: preserve the surviving candidates, never refill a window. */
  def applyExcluded[A](union: Vector[A], excluded: Vector[TermPlan])(document: A => LexDoc): Vector[A] =
    union.filterNot(a => excluded.exists(matches(_,document(a))))

  def metadataExcluded(values: Vector[LexDoc], excluded: Vector[TermPlan]): Boolean =
    values.exists(v => excluded.exists(matches(_,v)))
}
