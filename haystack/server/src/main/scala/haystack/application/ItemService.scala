package haystack.application

import haystack.domain.*
import haystack.query.{FindInput, FindPage, InvalidCursor, InvalidQuery, Query, QueryDiagnostic, SearchInput, SearchResult, Span}
import haystack.storage.CommitSuccess
import izumi.functional.bio.{Error2, F}
import java.time.Instant
import ponygirls.retrieval.RetrievalError
import ponygirls.storage.StorageFailure

type ItemFailure = Fault | StorageFailure
type QueryFailure = ItemFailure | InvalidQuery | InvalidCursor | RetrievalError

trait ItemQueries[F[+_, +_]] {
  def search(input: SearchInput): F[QueryFailure, SearchResult]
  def find(input: FindInput): F[QueryFailure, FindPage]
  def complete(fragment: String): F[ItemFailure, Vector[String]]
  def values(field: String): F[ItemFailure, Vector[String]]
}

trait ItemStore[F[+_, +_]] extends ItemQueries[F] {
  def read(key: ItemKey, revision: Option[Long]): F[ItemFailure, Option[StoredItem]]
  def history(key: ItemKey): F[ItemFailure, Vector[RevisionMeta]]
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): F[ItemFailure, CommitSuccess]
}

trait ItemChanges[F[+_, +_]] {
  def changed(key: String, revision: Long): F[ItemChanges.Disconnected.type, Unit]
}
object ItemChanges {
  case object Disconnected
}

/** The item operations of the routes and of the MCP tools over the items' port. A failure of the store is raised as
  * the port raised it, whatever its class: `put` then tells nobody of a change, and its caller sends the same request
  * again under the same request id (`ItemRepository`: recorded if the write took effect, decided afresh if not). */
trait ItemService[F[+_, +_]] extends ItemQueries[F] {
  def get(key: String, revision: Option[Long]): F[ItemFailure, StoredItem]
  def completeAt(query: String, caret: Int): F[ItemFailure | InvalidQuery, Vector[String]]
  def history(key: String): F[ItemFailure, Vector[RevisionMeta]]
  def put(key: String, documentJson: String, expectedRevision: Long, requestId: String, principal: Principal): F[ItemFailure, CommitSuccess]
}

object ItemService {
  final class Impl[F[+_, +_]: Error2](store: ItemStore[F], changes: ItemChanges[F], now: F[Nothing, Instant]) extends ItemService[F] {
    export store.{search, find, complete, values}

    private def decode[A](value: => A): F[Fault, A] = F.fromEither {
      try Right(value) catch { case refused: Fault => Left(refused) }
    }

    def get(key: String, revision: Option[Long]): F[ItemFailure, StoredItem] = for {
      decoded <- decode(QualifiedId.decodeKey(key))
      _ <- F.ifThenFail(revision.exists(n => n <= 0 || n > Int.MaxValue))(Fault("bad-envelope", "revision must be positive"))
      item <- store.read(decoded, revision).fromOption(Fault("not-found", "item not found"))
    } yield item

    def history(key: String): F[ItemFailure, Vector[RevisionMeta]] = decode(QualifiedId.decodeKey(key)).flatMap(store.history)

    def completeAt(query: String, caret: Int): F[ItemFailure | InvalidQuery, Vector[String]] = for {
      _ <- F.ifThenFail(query.length > Query.MaxChars)(new InvalidQuery(Vector(QueryDiagnostic(s"query exceeds ${Query.MaxChars} characters", Span(0, query.length)))))
      _ <- F.ifThenFail(caret < 0 || caret > query.length ||
        caret > 0 && caret < query.length && Character.isHighSurrogate(query.charAt(caret - 1)) && Character.isLowSurrogate(query.charAt(caret)))(Fault("bad-envelope", "invalid caret"))
      values <- store.complete(query.take(caret).split("\\s+", -1).lastOption.getOrElse(""))
    } yield values

    def put(key: String, documentJson: String, expectedRevision: Long, requestId: String, principal: Principal): F[ItemFailure, CommitSuccess] = for {
      operation <- decode(OperationEnvelope.accept(key, documentJson, expectedRevision, requestId))
      at <- now
      result <- store.commit(operation, principal, at)
      // Only acknowledged fresh commits invalidate. Failure/replay never does.
      // Notification is advisory; a disconnect cannot undo a committed write.
      _ <- F.unless(result.replayed)(changes.changed(key, result.revision).catchAll(_ => F.unit))
    } yield result
  }
}
