package haystack.query

import java.time.Instant
import ponygirls.retrieval.{RetrievalError, RetrievalMode, RetrievalReads, UnavailableReason}
import haystack.domain.{ItemKey, QualifiedId, StoredItem}

/** One request of the unified search as a store answers it: the query's plan, the mode that answers (none for a query
  * without search text), a query vector for each search text by its number (semantic and hybrid), the order, the
  * position the page continues after, how many rows, whether evidence is wanted, the instant of the index's scope,
  * and the bounds of a nearest set. An input that breaks an invariant of these cannot be built. */
final case class FindInput(plan: FindPlan, mode: Option[RetrievalMode], vectors: Map[Int, List[Double]], order: FindOrder,
  after: Option[FindPosition], limit: Int, evidence: Boolean, now: Instant, bounds: FindBounds) {
  require(limit >= 1 && limit <= FindInput.MaxLimit, s"a page has 1 to ${FindInput.MaxLimit} rows")
  require(mode.nonEmpty == plan.texts.nonEmpty, "a mode answers exactly a query with search text")
  require(vectors.keySet == (if (nearest) plan.texts.map(_.number).toSet else Set.empty[Int]), "a vector for every search text exactly in semantic and hybrid mode")
  require(order != FindOrder.Relevance || plan.texts.nonEmpty, "relevance order needs a search text")
  require(after.forall {
    case _: FindPosition.Column => order != FindOrder.Relevance
    case _: FindPosition.Relevance => order == FindOrder.Relevance
  }, "the position is of the kind of the order")
  /** Whether search texts match by their words. */
  def lexical: Boolean = mode.exists(_ != RetrievalMode.Semantic)
  /** Whether nearest sets are read and search texts match by membership in them. */
  def nearest: Boolean = mode.exists(_ != RetrievalMode.Lexical)
}
object FindInput {
  val MaxLimit = 100
}
/** One record of an answer. `score`: in a relevance-ordered answer. `description` and `evidence`: where asked for. */
final case class FindRow(summary: SearchSummary, score: Option[BigDecimal], description: Option[DescriptionStart], evidence: Vector[Evidence]) {
  /** The row's place in `order`: what the next page continues after. */
  def position(order: FindOrder): FindPosition = order match {
    case FindOrder.Column(sort) => FindPosition.Column(Search.searchPosition(summary, sort))
    case FindOrder.Relevance => FindPosition.Relevance(score.getOrElse(throw new IllegalArgumentException("a row of a column order has no score")), summary.modifiedAt, summary.project, summary.item)
  }
}
/** One page. `more`: rows follow it at its state. `total`: in a relevance-ordered answer, how many records the query
  * selects. `pending`: the largest count, over the search texts, of records whose current revision is not published. */
final case class FindPage(rows: Vector[FindRow], more: Boolean, total: Option[Long], pending: Long)

/** One answer of the unified search over all current items of one state and the index's view of the same state: the
  * in-memory store and ClickHouse. */
object FindKernel {
  /** `items`: every current item. `index`: the read view of the index the items are projected into; none for a
    * repository that projects into none. `indexable`: whether an item's text may be found by its words now
    * (`Evaluator.evaluate`). */
  def answer(items: Vector[StoredItem], input: FindInput, index: Option[RetrievalReads], indexable: StoredItem => Boolean): FindPage = {
    input.order match {
      case FindOrder.Column(sort) => Search.validateSort(sort)
      case FindOrder.Relevance => ()
    }
    val plan = input.plan
    // Reverse edges must be built from the entire corpus, as `Search.search` builds them.
    val reverse = items.flatMap(s => s.document.links.map { case (_, target) => target -> s.key }).groupMap(_._1)(_._2)
    val incoming: Evaluator.IncomingLinks = (p, i) => reverse.getOrElse(QualifiedId.encodeKey(ItemKey(p, i)), Vector.empty)
    def holds(node: AstNode, item: StoredItem): Boolean = Evaluator.evaluate(node, item, incoming, indexable)
    val nearest: Vector[NearestSet] = if (!input.nearest) Vector.empty else {
      val view = index.getOrElse(throw RetrievalError.unavailable(UnavailableReason.NotConfigured))
      val current = items.iterator.map(item => item.key -> item).toMap
      plan.texts.map { text =>
        val context = AstNode.And(text.context)
        Nearest.read(view, text, input.vectors(text.number), plan.includeArchived, input.now, input.bounds, _.map { published =>
          current.get(published.key).filter(_.revision >= published.revision).fold(ContextVerdict.Absent)(item => if (holds(context, item)) ContextVerdict.Passes else ContextVerdict.Fails)
        })
      }
    }
    val members: Vector[Map[ItemKey, NearestMember]] = nearest.map(_.members.iterator.map(member => member.key -> member).toMap)
    final class Candidate(val item: StoredItem) {
      private val words = Array.fill(plan.texts.length)(Option.empty[Boolean])
      def byWords(text: Int): Boolean = words(text).getOrElse {
        val matched = holds(AstNode.And(plan.texts(text).atoms), item)
        words(text) = Some(matched)
        matched
      }
      def member(text: Int): Option[NearestMember] = if (input.nearest) members(text).get(item.key) else None
      private def satisfies(node: FindNode): Boolean = node match {
        case FindNode.And(children) => children.forall(satisfies)
        case FindNode.Or(children) => children.exists(satisfies)
        case FindNode.Pred(pred) => holds(AstNode.Pred(pred), item)
        case FindNode.Not(child) => !holds(child, item)
        case FindNode.Matches(text) => (input.lexical && byWords(text)) || member(text).nonEmpty
      }
      lazy val selected: Boolean = satisfies(plan.tree)
      lazy val summary: SearchSummary = Search.summary(item)
      lazy val score: BigDecimal = Score.sum(plan.texts.indices.flatMap { text =>
        Option.when(input.lexical && byWords(text))(Score.contribution(Score.LexicalRank)) ++ member(text).map(found => Score.contribution(found.rank))
      })
      def row(scored: Boolean): FindRow = {
        val entries = if (!input.evidence) Vector.empty[Evidence] else {
          val byWord = if (input.lexical) plan.texts.indices.find(byWords).map(text => Evidence.words(item.document, item.revision, plan.texts(text))) else None
          val byMeaning = plan.texts.indices.iterator.flatMap(member).nextOption().map(Evidence.meaning)
          byWord.toVector ++ byMeaning
        }
        FindRow(summary, Option.when(scored)(score), Option.when(input.evidence)(Evidence.description(item.document.description)), entries)
      }
    }
    val selected = items.iterator.map(new Candidate(_)).filter(_.selected).toVector
    /** The rows after the input's position, in the order `compare` gives, cut to a page. */
    def page[P](position: Candidate => P, after: Option[P], compare: (P, P) => Int, total: Option[Long], scored: Boolean): FindPage = {
      val following = selected.map(candidate => candidate -> position(candidate)).filter((_, at) => after.forall(compare(at, _) > 0))
        .sortWith((a, b) => compare(a._2, b._2) < 0).map(_._1)
      FindPage(following.take(input.limit).map(_.row(scored)), following.length > input.limit, total, nearest.map(_.pending).maxOption.getOrElse(0L))
    }
    input.order match {
      case FindOrder.Column(sort) =>
        page[SearchPosition](candidate => Search.searchPosition(candidate.summary, sort), input.after.collect { case FindPosition.Column(at) => at },
          Search.compareSearchPositions(_, _, sort), None, scored = false)
      case FindOrder.Relevance =>
        page[FindPosition.Relevance](candidate => FindPosition.Relevance(candidate.score, candidate.item.metadata.modifiedAt, candidate.item.key.project, candidate.item.key.item),
          input.after.collect { case at: FindPosition.Relevance => at }, FindPosition.compareRelevance, Some(selected.length.toLong), scored = true)
    }
  }
}
