package haystack.application

import cats.effect.IO
import cats.syntax.all.*
import haystack.domain.Fault
import haystack.query.*
import ponygirls.retrieval.{EmbeddingClient, QueryVector, RetrievalError, RetrievalMode, UnavailableReason}
import java.time.Instant

/** One answer of the unified search. `mode`: none for a query without search text. `defaulted`: the server chose the
  * mode. `fallbackReason`: why a defaulted answer is lexical. `nearestPerText`: how many records a nearest set holds,
  * where nearest sets were read. `cursor`: where rows follow the page. */
final case class FindAnswer(page: FindPage, mode: Option[RetrievalMode], defaulted: Boolean, fallbackReason: Option[UnavailableReason], relevanceOrdered: Boolean,
  nearestPerText: Option[Int], cursor: Option[String])

/** The unified search of the dashboard over a store's `find`: it reads the query, decides the mode, embeds the search
  * texts and continues cursors. `find`: one page of a store. `modes`: what the server offers. `embedding`: the client
  * of the query vectors, where one is configured. `bounds`: of a nearest set. `clock`: the instant of an answer.
  *
  * The decisions are made in this order, and the first refusal is the answer: the limit and the sort (`bad-envelope`);
  * the query (`invalid-query`); the cursor (`invalid-cursor`). Then the mode, for a query with search text: the
  * directive's, else the cursor's, else hybrid where the server offers it and otherwise lexical with the reason. Then
  * the bounds of a semantic or hybrid query (`invalid-query`). Then, for a mode a directive or a cursor names, whether
  * the server offers it (`unavailable`, never another mode). Then one query vector for each distinct embedding text,
  * one call after the other in the order of the search texts: a failure makes only a defaulted hybrid answer of a
  * first page lexical, with its reason. Then the store. */
final class FindService(find: FindInput => IO[FindPage], modes: List[RetrievalMode], embedding: Option[EmbeddingClient], bounds: FindBounds, clock: IO[Instant]) {
  /** The mode that answers and, for a defaulted lexical answer, why. */
  private final case class Resolved(mode: RetrievalMode, reason: Option[UnavailableReason])
  private def vectors(plan: FindPlan): IO[Map[Int, List[Double]]] =
    plan.texts.map(_.embeddingText).distinct.traverse { text =>
      QueryVector(embedding, RetrievalMode.Semantic, text).flatMap(vector => IO.fromOption(vector)(new IllegalStateException("no vector for a semantic query")).map(text -> _))
    }.map(byText => plan.texts.map(text => text.number -> byText.toMap.apply(text.embeddingText)).toMap)

  def answer(query: String, limit: Int, cursor: Option[String], sort: SearchSort, preferRelevance: Boolean, evidence: Boolean): IO[FindAnswer] = IO.defer {
    if (limit < 1 || limit > FindService.MaxLimit) throw Fault("bad-envelope", s"limit must be 1 to ${FindService.MaxLimit}")
    Search.validateSort(sort)
    val parsed = Parser.parseUnified(query)
    val plan = FindPlan.of(query, parsed)
    val directive = parsed.directive.map(_.mode)
    val scope = CursorScope(query, limit, sort, preferRelevance, plan.texts.nonEmpty, directive)
    val resumed = cursor.map(FindCursor.decode(_, scope))
    val asked: Option[Resolved] = Option.when(plan.texts.nonEmpty) {
      directive.map(Resolved(_, None))
        .orElse(resumed.map((answered, _) => Resolved(answered.mode.getOrElse(throw new IllegalStateException("a cursor of a text query without a mode")), answered.reason)))
        .getOrElse(if (modes.contains(RetrievalMode.Hybrid)) Resolved(RetrievalMode.Hybrid, None) else Resolved(RetrievalMode.Lexical, Some(UnavailableReason.NotConfigured)))
    }
    val nearest = asked.exists(_.mode != RetrievalMode.Lexical)
    if (nearest) FindPlan.requireSemanticBounds(plan)
    val named = directive.nonEmpty || resumed.nonEmpty
    if (named && asked.exists(resolved => !modes.contains(resolved.mode))) throw RetrievalError.unavailable(UnavailableReason.NotConfigured)
    val embedded: IO[(Option[Resolved], Map[Int, List[Double]])] =
      if (!nearest) IO.pure(asked -> Map.empty)
      else vectors(plan).map(asked -> _).recoverWith {
        case RetrievalError(_, _, Some(reason)) if !named => IO.pure(Some(Resolved(RetrievalMode.Lexical, Some(reason))) -> Map.empty[Int, List[Double]])
      }
    for {
      (resolved, queryVectors) <- embedded
      now <- clock
      mode = resolved.map(_.mode)
      reason = resolved.flatMap(_.reason)
      page <- find(FindInput(plan, mode, queryVectors, scope.order, resumed.map(_._2), limit, evidence, now, bounds))
    } yield FindAnswer(page, mode, plan.texts.nonEmpty && directive.isEmpty, reason, scope.order == FindOrder.Relevance,
      Option.when(mode.exists(_ != RetrievalMode.Lexical))(bounds.nearestPerText),
      Option.when(page.more)(FindCursor.encode(scope, Answered(mode, reason), page.rows.last.position(scope.order))))
  }
}
object FindService {
  val MaxLimit: Int = FindInput.MaxLimit
  /** The diagnostics of a query of the unified language; none for a valid one. The bounds of a semantic or hybrid
    * query are not among them: they depend on the mode that answers. */
  def analyze(query: String): Vector[QueryDiagnostic] = try { Parser.parseUnified(query); Vector.empty } catch { case e: InvalidQuery => e.diagnostics }
}
