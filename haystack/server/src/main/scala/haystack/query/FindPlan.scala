package haystack.query

import ponygirls.losslessjson.LosslessJson as J
import ponygirls.retrieval.{AttributeFilter, AttributeKey, AttributeValue, CandidatePolicy, RetrievalMode, RetrievalUnit}
import haystack.retrieval.ProjectionPolicy

/** The expression of a find after the archive default, with each search text in the place of its first atom. */
sealed trait FindNode
object FindNode {
  final case class And(children: Vector[FindNode]) extends FindNode
  final case class Or(children: Vector[FindNode]) extends FindNode
  final case class Pred(pred: Predicate) extends FindNode
  /** What stands under a `NOT` keeps Browse's meaning in every mode. */
  final case class Not(child: AstNode) extends FindNode
  /** The search text of this number: matched by its words, by its nearest set or by either, as the mode says. */
  final case class Matches(text: Int) extends FindNode
}
/** One search text: the positive text atoms that are direct children of one `And` node (or one such atom under an
  * `Or`), in source order. `embeddingText`: what is embedded for it. `context`: every subtree conjoined with it that
  * holds no positive text atom, those of its own `And` first; a record of its nearest set satisfies all of them.
  * `span`: from its first atom to its last. */
final case class SearchText(number: Int, atoms: Vector[AstNode], embeddingText: String, context: Vector[AstNode], span: Span)
/** A query of the unified language as `find` evaluates it. `texts` are numbered from 0 in the source order of their
  * first atoms. `includeArchived`: whether the query has an archive selector, so that no archive default applies. */
final case class FindPlan(tree: FindNode, texts: Vector[SearchText], includeArchived: Boolean)
object FindPlan {
  val TooManyTextsText = s"a semantic or hybrid query has at most ${FindBounds.MaxSemanticTexts} search texts; use mode:lexical for more"
  val TextTooLongText = s"a search text of a semantic or hybrid query has at most ${RetrievalUnit.MaxQueryLength} characters; use mode:lexical for a longer one"
  /** The attributes the projection holds beside the project: a context member that is one of these predicates is an
    * equality filter of the index. */
  private val ProjectedMeta = Set("type", "status", "importance", "human-attention")
  private val ProjectAttribute = "project"

  private def atomSpan(atom: AstNode): Span = atom match {
    case AstNode.Text(_, span) => span
    case AstNode.Phrase(_, span) => span
    case other => throw new IllegalArgumentException("not a text atom: " + other.getClass.getSimpleName)
  }
  private def isAtom(node: AstNode): Boolean = node match {
    case _: AstNode.Text | _: AstNode.Phrase => true
    case _ => false
  }
  private def holdsPositiveText(node: AstNode): Boolean = node match {
    case AstNode.And(children) => children.exists(holdsPositiveText)
    case AstNode.Or(children) => children.exists(holdsPositiveText)
    case _: AstNode.Not | _: AstNode.Pred => false
    case _ => true
  }

  /** `parsed` is `Parser.parseUnified(query)`: the atoms' spans are read in `query`. */
  def of(query: String, parsed: ParsedQuery): FindPlan = {
    // In the order they are met; numbered afterwards, by the place of their first atoms.
    val met = Vector.newBuilder[(Vector[AstNode], Vector[AstNode])]
    var count = 0
    def text(atoms: Vector[AstNode], context: Vector[AstNode]): FindNode = { met += atoms -> context; count += 1; FindNode.Matches(count - 1) }
    def build(node: AstNode, above: Vector[AstNode]): FindNode = node match {
      case AstNode.And(children) =>
        val context = children.filterNot(holdsPositiveText) ++ above
        val atoms = children.filter(isAtom)
        FindNode.And(children.flatMap { child =>
          if (!isAtom(child)) Some(build(child, context))
          else if (child eq atoms.head) Some(text(atoms, context))
          else None
        })
      case AstNode.Or(children) => FindNode.Or(children.map(build(_, above)))
      case AstNode.Not(child) => FindNode.Not(child)
      case AstNode.Pred(pred) => FindNode.Pred(pred)
      case atom => text(Vector(atom), above)
    }
    val built = build(Query.applyArchiveDefault(parsed.expression), Vector.empty)
    val found = met.result()
    val inSourceOrder = found.indices.sortBy(index => atomSpan(found(index)._1.head).start).toVector
    val number = inSourceOrder.zipWithIndex.toMap
    def numbered(node: FindNode): FindNode = node match {
      case FindNode.And(children) => FindNode.And(children.map(numbered))
      case FindNode.Or(children) => FindNode.Or(children.map(numbered))
      case FindNode.Matches(index) => FindNode.Matches(number(index))
      case other => other
    }
    def embedded(atom: AstNode): String = atom match {
      case AstNode.Text(_, span) => query.substring(span.start, span.end)
      case AstNode.Phrase(_, span) => J.parse(query.substring(span.start, span.end), J.StandardLimits) match {
        case Right(string: J.Str) => string.value
        case _ => throw new IllegalArgumentException("the phrase is not a quoted string of the query")
      }
      case other => throw new IllegalArgumentException("not a text atom: " + other.getClass.getSimpleName)
    }
    val texts = inSourceOrder.map { index =>
      val (atoms, context) = found(index)
      SearchText(number(index), atoms, atoms.map(embedded).mkString(" "), context, Span(atomSpan(atoms.head).start, atomSpan(atoms.last).end))
    }
    FindPlan(numbered(built), texts, parsed.expression.exists(Query.hasArchiveSelector))
  }

  /** The equality filters the index applies for the search text: the context members that are themselves a predicate
    * of an attribute the projection holds, each once, in source order, as many as the index takes. The context check
    * covers every member, these among them. */
  def filters(text: SearchText): Vector[AttributeFilter] = text.context.collect {
    case AstNode.Pred(Predicate.Project(value, span)) => span.start -> AttributeFilter.Equal(AttributeKey.parse(ProjectAttribute), AttributeValue(value))
    case AstNode.Pred(Predicate.Meta(field, value, span)) if ProjectedMeta(field) => span.start -> AttributeFilter.Equal(AttributeKey.parse(field), AttributeValue(value))
  }.sortBy(_._1).map(_._2).distinct.take(RetrievalUnit.MaxFilters)

  /** The bounds of a query whose mode is semantic or hybrid: `InvalidQuery` with one diagnostic, for more search texts
    * than `FindBounds.MaxSemanticTexts`, else for the first search text whose embedding text is too long. */
  def requireSemanticBounds(plan: FindPlan): Unit = {
    def refuse(message: String, span: Span): Nothing = throw new InvalidQuery(Vector(QueryDiagnostic(message, span)))
    plan.texts.lift(FindBounds.MaxSemanticTexts).foreach(text => refuse(TooManyTextsText, atomSpan(text.atoms.head)))
    plan.texts.find(_.embeddingText.length > RetrievalUnit.MaxQueryLength).foreach(text => refuse(TextTooLongText, text.span))
  }
}
/** How many records a nearest set holds, how many hits a page of the index's ranking has, and how many hits a read
  * of the ranking after the first asks for: a whole number of pages. The first read asks for one page; whatever a
  * read carries, its hits are taken page by page ([[Nearest.read]]). */
final case class FindBounds(nearestPerText: Int, nearestPage: Int, nearestLater: Int) {
  require(nearestPerText >= 1 && nearestPage >= 1, "the bounds of a nearest set are positive")
  require(nearestLater >= nearestPage && nearestLater % nearestPage == 0, "a later read of a nearest set asks for a whole number of pages")
}
object FindBounds {
  val NearestPerText = 100
  val NearestPage = 100
  /** Every read a page: the bounds of a store whose index bounds one answer (ClickHouse: a read is one answer of the
    * engine, which carries the text of every hit's chunk). */
  val Paged: FindBounds = FindBounds(NearestPerText, NearestPage, NearestPage)
  /** The bounds of a store whose index bounds no answer (PostgreSQL, the in-memory store), under `policy`: a read
    * after the first asks for as many pages as carry at most the chunk text of the heaviest page a policy admits
    * (`NearestPage` hits of `ProjectionPolicy.MaxChunkBytes` each), at least one page and at most the ranking
    * (`CandidatePolicy.rankingLimit`). Under chunks of 8 192 bytes that is the whole ranking; under the largest
    * chunks, a page, as [[Paged]]. */
  def weighed(policy: ProjectionPolicy): FindBounds =
    FindBounds(NearestPerText, NearestPage, NearestPage * math.min(ProjectionPolicy.MaxChunkBytes / policy.maxChunkBytes, CandidatePolicy.rankingLimit(RetrievalMode.Semantic) / NearestPage))
  val MaxSemanticTexts = 8
}
