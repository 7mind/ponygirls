package chronicle

/** One item of a text operand as it was typed: a bare word or a quoted phrase, decoded; `quoted` says which (of an
  * item typed more than once, of its first occurrence). An item's text alone decides what it asks: quoted or not, a
  * word or several. */
final case class TextItem(text: String,quoted: Boolean)
/** A text operand of an expression, a ''term'': the items that were typed together, in their order; one item where
  * every item is an operand of its own (ExpressionSyntax.Dialect). A term is its items' texts in order: `a "b c" d`
  * (three items) and `a b c d` (four) are two terms of one text. */
final case class TextTerm(items: List[TextItem]) {
  Check(items.nonEmpty && items.forall(item => item.text.nonEmpty && !item.text.contains(TextTerm.separator)),"internal","invalid text term")
  /** What is embedded for the term and shown as its operand: the items' texts joined by one space. */
  val text: String = items.map(_.text).mkString(" ")
  /** What a tree holds of the term ([[BooleanExpression.Text]]): of a term of one item the item's text, of several
    * their texts joined by U+0000, which no item holds; so two terms have one name exactly when their items' texts
    * are the same. */
  val name: String = items.map(_.text).mkString(TextTerm.separator.toString)
}
object TextTerm {
  private val separator='\u0000'
  /** The term of one item, typed without quotation marks. */
  def single(text: String): TextTerm = TextTerm(List(TextItem(text,false)))
}

enum BooleanExpression[+P] {
  case True extends BooleanExpression[Nothing]
  /** A text operand, by its name ([[TextTerm.name]]). */
  case Text(value: String) extends BooleanExpression[Nothing]
  case Field(predicate: P)
  case And(left: BooleanExpression[P], right: BooleanExpression[P])
  case Or(left: BooleanExpression[P], right: BooleanExpression[P])
  case Not(value: BooleanExpression[P])

  def containsText: Boolean = this match {
    case Text(_) => true
    case And(left,right) => left.containsText || right.containsText
    case Or(left,right) => left.containsText || right.containsText
    case Not(value) => value.containsText
    case True | Field(_) => false
  }

  def evaluate(text: String => Boolean, field: P => Boolean): Boolean = this match {
    case True => true
    case Text(value) => text(value)
    case Field(predicate) => field(predicate)
    case And(left,right) => left.evaluate(text,field) && right.evaluate(text,field)
    case Or(left,right) => left.evaluate(text,field) || right.evaluate(text,field)
    case Not(value) => !value.evaluate(text,field)
  }
}
