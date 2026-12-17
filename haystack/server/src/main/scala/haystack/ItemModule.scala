package haystack

import cats.effect.IO
import distage.{ModuleDef, TagKK}
import haystack.application.*
import haystack.domain.*
import haystack.query.{FindInput, FindPage, InvalidCursor, InvalidQuery, SearchInput, SearchResult}
import haystack.storage.{CommitSuccess, ItemRepository}
import izumi.functional.bio.Error2
import java.time.Instant
import ponygirls.retrieval.RetrievalError
import ponygirls.storage.StorageFailure

type ItemApi = ItemService[CheckedIO]

object ItemModule extends ModuleDef {
  include(logic[CheckedIO])
  make[Error2[CheckedIO]].from[CheckedIOError]
  make[ItemStore[CheckedIO]].from[RepositoryItems]

  def logic[F[+_, +_]: TagKK]: ModuleDef = new ModuleDef {
    make[ItemService[F]].from[ItemService.Impl[F]]
  }

  def notifications(publish: (String, Long) => IO[Unit]): ItemChanges[CheckedIO] =
    (key, revision) => publish(key, revision).attempt.map(_.left.map(_ => ItemChanges.Disconnected))
}

/** Lift only refusals the existing store and query ports declare. Unclassified IO failures keep their original cause. */
final class RepositoryItems(repo: ItemRepository) extends ItemStore[CheckedIO] {
  private def item[A](action: IO[A]): CheckedIO[ItemFailure, A] =
    action.map[Either[ItemFailure, A]](Right(_)).recover {
      case refused: Fault => Left(refused)
      case failed: StorageFailure => Left(failed)
    }
  private def query[A](action: IO[A]): CheckedIO[QueryFailure, A] =
    item(action).recover[Either[QueryFailure, A]] {
      case invalid: InvalidQuery => Left(invalid)
      case invalid: InvalidCursor => Left(invalid)
      case failed: RetrievalError => Left(failed)
    }
  def read(key: ItemKey, revision: Option[Long]): CheckedIO[ItemFailure, Option[StoredItem]] =
    item(revision.fold(repo.current(key))(repo.revision(key, _)))
  def history(key: ItemKey): CheckedIO[ItemFailure, Vector[RevisionMeta]] = item(repo.history(key))
  def commit(operation: AcceptedOperation, principal: Principal, now: Instant): CheckedIO[ItemFailure, CommitSuccess] =
    item(repo.commit(operation, principal, now))
  def search(input: SearchInput): CheckedIO[QueryFailure, SearchResult] = query(repo.search(input))
  def find(input: FindInput): CheckedIO[QueryFailure, FindPage] = query(repo.find(input))
  def complete(fragment: String): CheckedIO[ItemFailure, Vector[String]] = item(repo.complete(fragment))
  def values(field: String): CheckedIO[ItemFailure, Vector[String]] = item(repo.observedValues(field))
}
