package blabber.storage

import blabber.domain.CallerStanding
import cats.effect.IO
import ponygirls.auth.MemoryAccountStorage
import ponygirls.retrieval.RetrievalStore

/** The hand-written in-memory [[BlabberStorage]]: the in-memory chat store beside the shared module's in-memory
  * account storage. Tests and local experiments only: nothing survives the process, and production wiring never names
  * it. Its index is the chat store's own, by words ([[MemorySearchIndex]]): it has no embedding profile, so there is
  * nothing for a worker, and there is no layout to bring anywhere.
  *
  * `indexed`: whether an account's messages are found now ([[MemoryChatStore]]). `standing`: how a chat unit judges
  * its caller. */
final class MemoryBlabberStorage(val accounts: MemoryAccountStorage, indexed: String => Boolean, standing: CallerStanding) extends BlabberStorage {
  private val store = new MemoryChatStore(indexed, standing)
  val chat: ChatStore = store
  /** The one store: nothing in memory separates capacity. */
  val background: ChatStore = store
  val index: Option[RetrievalStore] = None
  val migrate: IO[Unit] = IO.unit
}
