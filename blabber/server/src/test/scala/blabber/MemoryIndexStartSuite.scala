package blabber

import blabber.IndexStartContract.{Job, Process, Store}
import blabber.storage.{BlabberStorage, MemoryBlabberStorage, StoreOpening}
import blabber.support.NoAccounts
import blabber.support.Fixtures.Projection
import cats.effect.{IO, Ref, Resource}
import java.time.Instant
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{AdoptedManifest, EmbeddingManifest, EmbeddingSpace, ManifestLedger, ManifestSource, RetrievalError, RetrievalProfile}

/** A composition of the case's own that outlives its starts, opened as `Main` opens it. Memory keeps no stored
  * incompatibility that could refuse a profile. Its test opening therefore provokes the refusal at the same
  * boundary, inside the real profile initialization's ledger unit, to exercise the start and its rollback. */
final class MemoryIndexStartSuite extends IndexStartContract {
  protected def label = "memory"
  protected def store: Resource[IO, Store] = Resource.eval(Ref.of[IO, Option[RetrievalProfile]](None).map { refused =>
    val opening = MemoryBlabberStorage.opening(java.time.Clock.systemUTC(), NoAccounts, Projection, IndexingPolicy.defaults)
    val checked = new StoreOpening {
      def unprofiled: IO[BlabberStorage] = opening.unprofiled
      def saved: IO[Option[AdoptedManifest]] = opening.saved
      def profiled(space: EmbeddingSpace, record: ManifestLedger => Unit): IO[BlabberStorage] = refused.get.flatMap { spoiled =>
        opening.profiled(space, ledger => {
          record(ledger)
          if (spoiled.contains(RetrievalProfile(space, Projection.id)))
            throw RetrievalError("config", "the memory test store refuses this profile")
        })
      }
    }
    new Store {
      private def storage: IO[MemoryBlabberStorage] = opening.unprofiled.map {
        case memory: MemoryBlabberStorage => memory
        case _: BlabberStorage => fail("the in-memory opening builds the in-memory storage")
      }
      private def ledger[A](read: ManifestLedger => A): IO[A] = storage.flatMap(s => IO.blocking(s.ledger.unit(read)))
      private def snapshot = storage.flatMap(_.indexInspection)
      def process: Resource[IO, Process] = Resource.pure(Process(checked, opening.saved *> storage.flatMap(_.chat.read(_ => true))))
      def history: IO[List[AdoptedManifest]] = ledger(_.history(ManifestLedger.MaxHistory))
      def jobs: IO[Vector[String]] = snapshot.map(_.jobs.map(_.toString))
      def indexing: IO[Vector[Job]] = snapshot.map(_.jobs.map(job => Job(job.id, job.profile, job.state, job.attempts)))
      val queued = "Queued"
      val complete = "Complete"
      def published: IO[Vector[String]] = snapshot.map(rows => rows.generations.map(_.toString) ++ rows.publications.map(_.toString))
      // A profile is a handle, not a row on this store.
      def profiles: IO[Int] = IO.pure(0)
      def adopt(manifest: EmbeddingManifest, at: Instant): IO[Unit] = ledger(_.adopt(manifest, ManifestSource.Reported, at)).void
      def spoil(profile: RetrievalProfile): IO[Unit] = refused.set(Some(profile))
    }
  })
}
