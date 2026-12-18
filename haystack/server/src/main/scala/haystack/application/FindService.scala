package haystack.application

import haystack.domain.Fault
import haystack.query.*
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import ponygirls.retrieval.{RetrievalError, RetrievalMode, UnavailableReason}

/** One answer of the unified search. `mode`: none for a query without search text. `defaulted`: the server chose the
  * mode. `fallbackReason`: why a defaulted answer is lexical. `nearestPerText`: how many records a nearest set holds,
  * where nearest sets were read. `cursor`: where rows follow the page. */
final case class FindAnswer(page: FindPage, mode: Option[RetrievalMode], defaulted: Boolean, fallbackReason: Option[UnavailableReason], relevanceOrdered: Boolean,
  nearestPerText: Option[Int], cursor: Option[String])

/** The unified search of the dashboard over the items' `find`.
  *
  * The decisions are made in this order, and the first refusal is the answer: the limit and the sort (`bad-envelope`);
  * the query (`invalid-query`); the cursor (`invalid-cursor`). Then the mode, for a query with search text: the
  * directive's, else the cursor's, else hybrid where the server offers it and otherwise lexical with the reason. Then
  * the bounds of a semantic or hybrid query (`invalid-query`). Then, for a mode a directive or a cursor names, whether
  * the server offers it (`unavailable`, never another mode). Then one query vector for each distinct embedding text,
  * one call after the other in the order of the search texts: a failure makes only a defaulted hybrid answer of a
  * first page lexical, with its reason. Then the store. */
trait FindService[F[+_, +_]] {
  def answer(query: String, limit: Int, cursor: Option[String], sort: SearchSort, preferRelevance: Boolean, evidence: Boolean): F[QueryFailure, FindAnswer]
}
object FindService {
  val MaxLimit: Int = FindInput.MaxLimit
  /** The diagnostics of a query of the unified language; none for a valid one. The bounds of a semantic or hybrid
    * query are not among them: they depend on the mode that answers. */
  def analyze(query: String): Vector[QueryDiagnostic] = try { Parser.parseUnified(query); Vector.empty } catch { case e: InvalidQuery => e.diagnostics }

  final class Impl[F[+_, +_]: Error2](items: ItemService[F], settings: RetrievalSettings, embedding: QueryVectors[F], bounds: FindBounds, clock: F[Nothing, Instant])
    extends FindService[F] {
    private type Vectors = Map[Int, List[Double]]
    private def vectors(plan: FindPlan): F[UnavailableReason, Vectors] =
      F.traverse(plan.texts.map(_.embeddingText).distinct) { text =>
        embedding.vector(RetrievalMode.Semantic, text).map(vector => text -> vector.getOrElse(throw new IllegalStateException("no vector for a semantic query")))
      }.map { pairs =>
        val byText = pairs.toMap
        plan.texts.map(text => text.number -> byText(text.embeddingText)).toMap
      }

    /** The synchronous language and cursor codecs signal their refusals by throwing. */
    private def decode[A](step: => A): F[Fault | InvalidQuery | InvalidCursor, A] = F.fromEither {
      try Right(step) catch {
        case fault: Fault => Left(fault)
        case invalid: InvalidQuery => Left(invalid)
        case invalid: InvalidCursor => Left(invalid)
      }
    }
    private def requested(scope: CursorScope, resumed: Option[Answered]): Answered =
      if (!scope.texts) Answered(None, None)
      else if (scope.directive.nonEmpty) Answered(scope.directive, None)
      else resumed.getOrElse {
        if (settings.modes.contains(RetrievalMode.Hybrid)) Answered(Some(RetrievalMode.Hybrid), None)
        else Answered(Some(RetrievalMode.Lexical), Some(UnavailableReason.NotConfigured))
      }

    private def embed(plan: FindPlan, asked: Answered, named: Boolean): F[RetrievalError, (Answered, Vectors)] =
      if (!asked.mode.exists(_ != RetrievalMode.Lexical)) F.pure(asked -> Map.empty)
      else vectors(plan).map(asked -> _).catchAll { reason =>
        if (named) F.fail(RetrievalError.unavailable(reason))
        else F.pure(Answered(Some(RetrievalMode.Lexical), Some(reason)) -> Map.empty[Int, List[Double]])
      }

    def answer(query: String, limit: Int, cursor: Option[String], sort: SearchSort, preferRelevance: Boolean, evidence: Boolean): F[QueryFailure, FindAnswer] = for {
      _ <- F.ifThenFail(limit < 1 || limit > MaxLimit)(Fault("bad-envelope", s"limit must be 1 to $MaxLimit"))
      _ <- decode(Search.validateSort(sort))
      parsed <- decode(Parser.parseUnified(query))
      plan = FindPlan.of(query, parsed)
      scope = CursorScope(query, limit, sort, preferRelevance, plan.texts.nonEmpty, parsed.directive.map(_.mode))
      resumed <- decode(cursor.map(FindCursor.decode(_, scope)))
      asked = requested(scope, resumed.map(_._1))
      named = scope.directive.nonEmpty || resumed.nonEmpty
      _ <- F.when(asked.mode.exists(_ != RetrievalMode.Lexical))(decode(FindPlan.requireSemanticBounds(plan)))
      _ <- F.ifThenFail(named && asked.mode.exists(mode => !settings.modes.contains(mode)))(RetrievalError.unavailable(UnavailableReason.NotConfigured))
      (resolved, queryVectors) <- embed(plan, asked, named)
      now <- clock
      page <- items.find(FindInput(plan, resolved.mode, queryVectors, scope.order, resumed.map(_._2), limit, evidence, now, bounds))
    } yield FindAnswer(page, resolved.mode, scope.texts && scope.directive.isEmpty, resolved.reason, scope.order == FindOrder.Relevance,
      Option.when(resolved.mode.exists(_ != RetrievalMode.Lexical))(bounds.nearestPerText),
      Option.when(page.more)(FindCursor.encode(scope, resolved, page.rows.last.position(scope.order))))
  }
}
