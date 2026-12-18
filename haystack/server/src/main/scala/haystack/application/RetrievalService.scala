package haystack.application

import haystack.retrieval.ProjectionPolicy
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import ponygirls.retrieval.*
import ponygirls.storage.StorageFailure

type RetrievalFailure = RetrievalError | StorageFailure

/** Each call is a separate read-only unit of the shared index. */
trait RetrievalUnits[F[+_, +_]] {
  def read[A](work: RetrievalReads => A): F[RetrievalFailure, A]
}

/** A query uses the same admitted client as the worker, outside any unit of work. */
trait QueryVectors[F[+_, +_]] {
  def vector(mode: RetrievalMode, text: String): F[UnavailableReason, Option[List[Double]]]
}

/** Semantic modes need both a registered index profile and a query client. */
final case class RetrievalSettings(policy: ProjectionPolicy, profile: Option[RetrievalProfile], clientConfigured: Boolean) {
  val modes: List[RetrievalMode] = if (clientConfigured && profile.nonEmpty)
    List(RetrievalMode.Lexical, RetrievalMode.Semantic, RetrievalMode.Hybrid) else List(RetrievalMode.Lexical)
}
final case class Retrieved(mode: RetrievalMode, page: RetrievalPage, fallback: Option[UnavailableReason])

trait RetrievalService[F[+_, +_]] {
  def settings: RetrievalSettings
  def search(text: String, requested: Option[RetrievalMode], project: Option[String], includeArchived: Boolean, offset: Int, limit: Int): F[RetrievalFailure, Retrieved]
}

object RetrievalService {
  final class Impl[F[+_, +_]: Error2](val settings: RetrievalSettings, index: RetrievalUnits[F], vectors: QueryVectors[F], clock: F[Nothing, Instant])
    extends RetrievalService[F] {
    def search(text: String, requested: Option[RetrievalMode], project: Option[String], includeArchived: Boolean, offset: Int, limit: Int): F[RetrievalFailure, Retrieved] = {
      def page(mode: RetrievalMode, reason: Option[UnavailableReason]): F[RetrievalFailure, Retrieved] = for {
        now <- clock
        query = RetrievalQuery(Principals.one("authenticated"), text, mode,
          project.toVector.map(p => AttributeFilter.Equal(AttributeKey.parse("project"), AttributeValue(p))), includeArchived, offset, limit, EpochSeconds.fromInstant(now))
        vector <- vectors.vector(mode, text).leftMap(RetrievalError.unavailable)
        ranked <- index.read(_.search(query, vector))
        // Recheck eligibility and ACLs on a fresh view. Keep the hit's immutable version and the original counts.
        visible <- index.read(view => ranked.hits.filter(hit => view.visible(query, hit)))
      } yield Retrieved(mode, ranked.copy(hits = visible), reason)

      // Only a defaulted MCP request can change modes. The HTTP API always names a mode.
      requested match {
        case Some(mode) => page(mode, None)
        case None if settings.modes.contains(RetrievalMode.Hybrid) => page(RetrievalMode.Hybrid, None).catchAll {
          case RetrievalError(_, _, Some(reason)) => page(RetrievalMode.Lexical, Some(reason))
          case other => F.fail(other)
        }
        case None => page(RetrievalMode.Lexical, Some(UnavailableReason.NotConfigured))
      }
    }
  }
}
