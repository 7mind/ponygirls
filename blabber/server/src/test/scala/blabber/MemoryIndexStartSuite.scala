package blabber

import blabber.IndexStartContract.{Job, Process, Store}
import blabber.storage.{BlabberStorage, MemoryBlabberStorage}
import blabber.support.NoAccounts
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Resource}
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, ManifestLedger, ManifestSource, RetrievalProfile}

/** The start of a server's index on the in-memory store: a composition of the case's own that outlives the processes
  * of the case, opened as `Main` opens it. The three cases that state the start through the record of manifests alone
  * run. The eight that need an inspection of the store (jobs, publications, profiles) and an injected profile refusal
  * are not registered here ([[IndexStartContract.inspects]] names them): split off by the coordinator as a follow-up
  * unit, after the branch that rewrites the shared in-memory index is merged, since those hooks would touch that
  * index. */
final class MemoryIndexStartSuite extends IndexStartContract {
  protected def label = "memory"
  override protected def inspects: Boolean = false
  private val unread = IO.raiseError[Nothing](new UnsupportedOperationException("the in-memory index keeps its rows to itself"))
  protected def store: Resource[IO, Store] = Resource.eval(IO {
    val opening = MemoryBlabberStorage.opening(java.time.Clock.systemUTC(), NoAccounts, Projection, IndexingPolicy.defaults)
    new Store {
      private def storage: IO[MemoryBlabberStorage] = opening.unprofiled.map {
        case memory: MemoryBlabberStorage => memory
        case other: BlabberStorage => throw new IllegalStateException("the in-memory opening builds the in-memory storage")
      }
      def process: Resource[IO, Process] = Resource.pure(Process(opening, IO.pure(true)))
      def history: IO[List[AdoptedManifest]] = storage.map(_.ledger.unit(_.history(ManifestLedger.MaxHistory)))
      def jobs: IO[Vector[String]] = unread
      def indexing: IO[Vector[Job]] = unread
      val queued = "Queued"
      val complete = "Complete"
      def published: IO[Vector[String]] = unread
      def profiles: IO[Int] = unread
      def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit] = storage.map(_.ledger.unit(_.adopt(manifest, ManifestSource.Reported, at))).void
      def spoil(profile: RetrievalProfile): IO[Unit] = unread
    }
  })
}
