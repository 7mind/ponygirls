package blabber.storage

import blabber.auth.Standing
import cats.effect.IO
import java.time.Clock
import ponygirls.auth.{MemoryAccountStorage, MemoryMonitor}
import ponygirls.retrieval.RetrievalStore

/** The hand-written in-memory [[BlabberStorage]]: the in-memory chat store and the shared module's in-memory account
  * storage as one store. Tests and local experiments only: nothing survives the process, and production wiring never
  * names it. Its index is the chat store's own, by words ([[MemorySearchIndex]]): it has no embedding profile, so there
  * is nothing for a worker, and there is no layout to bring anywhere.
  *
  * '''One lock.''' Every unit of work of the chat store and of the account storage runs under the one lock of this
  * composition, one at a time, those that only read too. A chat unit that judges its caller reads the account rows as
  * they are, holding the lock, and opens no unit of the account storage: the judgement and the unit's work are one
  * unit of work. No unit waits for a unit of the other store while it holds what that one needs.
  *
  * `clock` stamps what the account storage creates. `indexed`: whether an account's messages are found now
  * ([[MemoryChatStore]]). `standing`: the rule by which a chat unit judges its caller. */
final class MemoryBlabberStorage(clock: Clock, indexed: String => Boolean, standing: Standing) extends BlabberStorage {
  private val monitor = MemoryMonitor.alone()
  val accounts: MemoryAccountStorage = new MemoryAccountStorage(clock, fingerprints => fingerprints, monitor)
  private val store = new MemoryChatStore(monitor, indexed, standing.in(accounts.held))
  val chat: ChatStore = store
  /** The one store: nothing in memory separates capacity. */
  val background: ChatStore = store
  val index: Option[RetrievalStore] = None
  val migrate: IO[Unit] = IO.unit
}
