package haystack.storage

import cats.effect.IO
import ponygirls.auth.AccountStorage
import ponygirls.retrieval.RetrievalStore

/** The storage of one Haystack server, whatever keeps it: its items, its accounts and its retrieval index as views of one
  * state, opened for one server configuration (the corpus policy, the embedding profile if any, the accounts' indexing
  * policy). The application, the routes and the indexing worker know these members only; each backend composes them in
  * one place, and no handle of a backend (a connection, a transaction, a lock) passes through a member.
  *
  * '''One state.''' What a unit of work of one member wrote, every later unit of work of any member reads; of a unit of
  * work that failed, none reads anything. What a member reports as done stays done for as long as the store exists.
  * In particular:
  *  - an item commit and its projection are one unit of work ([[ItemRepository]]): the index never holds a revision the
  *    items do not hold, nor the reverse;
  *  - a transaction of `accounts` reads, with the names the accounts themselves retain, the identities the items name
  *    (the creator of an item, the author of a revision, the principal of a recorded write, ASCII letters without case),
  *    as they are when it runs: such a name cannot be registered;
  *  - an indexing preference that a transaction of `accounts` committed decides every later query, claim and
  *    free-text atom: `items` and both index stores read the preferences `accounts` writes, under the indexing policy
  *    the storage was opened with.
  *
  * '''Start-up.''' `migrate` first: no other member is used before it has succeeded. `accounts` needs nothing more.
  * `initializeProjection` next, before an item is committed and before the index is read or worked. Storages opened
  * over the same store with other configurations each start this way; the last start-up decides under which corpus
  * policy the current items are projected. */
trait HaystackStorage {
  /** Brings the store to the layout this binary reads and binds it to the activity project, or verifies both: a store
    * bound to another project, or laid out by a binary this one does not know, is refused as `Fault("config", ..)` and
    * left unchanged. A backend may also refuse, with a failure of its own, a store whose data it cannot bring to that
    * layout; the store is left unchanged then too. All or nothing; repeating it changes nothing; concurrent calls take
    * effect one after another. */
  def migrate(activityProjectId: String): IO[Unit]
  /** The items. Its commits project under the corpus policy and its `search` reads the indexing preferences. */
  def items: ItemRepository
  /** The accounts: sessions, issued tokens, the declared directory's fingerprints, imperative accounts and indexing
    * preferences, with Haystack's retained identities. */
  def accounts: AccountStorage
  /** The index of Haystack's namespace for queries, account-controlled by the preferences of `accounts`: each unit of
    * work runs on the capacity requests share. */
  def index: RetrievalStore
  /** The same index for the indexing worker: its units of work run on capacity of their own where the backend
    * separates one, so that requests and the reload of the accounts never wait behind the worker. */
  def background: RetrievalStore
  /** Projects every current item again as a commit would, under the storage's corpus policy and profile, and gives a
    * publication without owners the creator of its item and the author of exactly the revision it was built from
    * (none when the store no longer holds that revision: the publication stays hidden and is rebuilt). Item by item,
    * each with its projection in one unit of work; an item whose stored text cannot be read fails it `unavailable` and
    * leaves the items before it projected. Repeating it changes nothing. It never changes an item or its history. */
  def initializeProjection: IO[Unit]
}
object HaystackStorage {
  /** The namespace of Haystack's sources in an index: `index.namespace` of every storage, which the worker's log lines name. */
  val IndexNamespace = "haystack"
}
