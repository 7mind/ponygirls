package blabber.storage

import cats.effect.IO
import ponygirls.auth.AccountStorage
import ponygirls.retrieval.RetrievalStore

/** Everything the service keeps, whatever keeps it: the composition `Main` builds for the store it was configured
  * with. Each member states its own guarantees ([[ChatStore]], `ponygirls.auth.AccountStorage`,
  * `ponygirls.retrieval.RetrievalStore`); the composition adds one sentence: ''what must change together is one unit
  * of work of the store''. A message and its source in the index are written by the chat unit that stores the message,
  * and an account unit and a chat unit of one composition read each other's rows as units of work that ended left
  * them, never a part of one.
  *
  * The PostgreSQL side is [[PostgresBlabberStorage]], one database for all of it; the hand-written in-memory side is
  * [[MemoryBlabberStorage]]. */
trait BlabberStorage {
  /** The chat store of the requests. */
  def chat: ChatStore
  /** The same chat data for work that no request waits for (retention, the live hints' reads, the projection at
    * start): on capacity of its own where the backend separates one, so that requests never wait for capacity
    * behind it. */
  def background: ChatStore
  /** The shared account storage: sessions, issued tokens, the declared directory's fingerprints, imperative accounts
    * and the indexing preferences. */
  def accounts: AccountStorage
  /** The index of the messages for the embedding worker, on the capacity of [[background]]: its jobs, leases and
    * vectors. None where the storage has no embedding profile; then nothing is embedded and search is by words. */
  def index: Option[RetrievalStore]
  /** Brings the store to the layout this binary reads, of the chat data, the accounts and the index, or verifies it:
    * a layout this binary does not know is refused. Repeating it changes nothing. */
  def migrate: IO[Unit]
}
