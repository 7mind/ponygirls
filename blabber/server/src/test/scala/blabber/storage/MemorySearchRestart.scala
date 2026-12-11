package blabber.storage

import blabber.support.{Fixtures, NoAccounts}
import cats.effect.{IO, Resource}
import java.time.Clock
import java.util.concurrent.atomic.AtomicReference
import ponygirls.auth.IndexingPolicy
import ponygirls.retrieval.{EmbeddingSpace, RetrievalProfile}

private[blabber] object MemorySearchRestart {
  /** Keep the process-local rows; the two worlds use the policy of the current start, with no account choices. */
  def open(from: IndexingPolicy, to: IndexingPolicy, space: EmbeddingSpace): Resource[IO, (BlabberStorage, IO[BlabberStorage])] = Resource.eval(IO {
    val indexing = new AtomicReference(from)
    val held = MemoryBlabberStorage.indexing(Clock.systemUTC(), _ => indexing.get().defaultEnabled, NoAccounts)
    val next = IO {
      indexing.set(to)
      held.profiled(RetrievalProfile(space, Fixtures.Projection.id))
    }
    (held, next)
  })
}
