package blabber.storage

import blabber.auth.{BlabberAuth, DeclaredIdRecords}
import cats.effect.IO
import java.time.Instant
import ponygirls.auth.{AccountStorage, DeclaredInstallation}
import ponygirls.retrieval.{AdoptionHistory, IndexProbe, ModelReadingsStore, RetrievalStore}

/** Everything the service keeps, whatever keeps it: the composition `Main` builds for the store it was configured
  * with. Each member states its own guarantees ([[ChatStore]], `ponygirls.auth.AccountStorage`,
  * `ponygirls.retrieval.RetrievalStore`); the composition adds one sentence: ''what must change together is one unit
  * of work of the store''. A message and its source in the index are written by the chat unit that stores the message.
  * A chat unit judges its caller from the account rows as that unit reads them ([[ChatReads.standing]]). An account
  * unit that asks whether chat data names an account id reads the chat data as that unit reads it ([[accounts]]). An
  * installation of the declared directory and what it writes of the record of declared ids are one unit
  * ([[declared]]). A unit reads of the other rows what units of work that ended wrote, never a part of one.
  *
  * The PostgreSQL side is [[PostgresBlabberStorage]], one database for all of it; the hand-written in-memory side is
  * [[MemoryBlabberStorage]]; the ClickHouse side is `blabber.storage.clickhouse.ClickHouseBlabberStorage`, one database
  * of the storage engine for all of it. */
trait BlabberStorage {
  /** The chat store of the requests. */
  def chat: ChatStore
  /** The same chat data for work that no request waits for (retention, the live hints' reads, the projection at
    * start): on capacity of its own where the backend separates one, so that requests never wait for capacity
    * behind it. */
  def background: ChatStore
  /** The shared account storage: sessions, issued tokens, the declared directory's fingerprints, imperative accounts
    * and the indexing preferences. The identities it retains (`ponygirls.auth.IdentityHistory`, asked when an
    * imperative account takes a name) are the fingerprint rows and every account id that chat data names: retained at
    * least while a room (its creator, whoever archived it), a participant (its owner), a message (its account, the
    * owner of a handle among the outlooks its post reported) or a recipient names the id, read in the unit of work
    * that asks. A caller relies on that sentence alone. What becomes of an id once retention has deleted the last
    * message and participant that named it, and no room names it, is the store's (owner decision Q294): the
    * in-memory composition and PostgreSQL retain it no longer, so that a new imperative account may take the name;
    * the ClickHouse storage records each id that chat data names once and keeps it for the life of the store. Where
    * a store keeps such a name, a sign-up under it is refused, and so is an installation that declares it as an id
    * new to the record ([[declared]]), until `auth.reinstatedIds` lists it. */
  def accounts: AccountStorage
  /** The installation of a declared directory with a rule of the service on the record of declared ids
    * ([[blabber.auth.DeclaredIds]]). In one unit of work: the shared check against imperative accounts, then `check`
    * with the record of that unit and the configuration being installed, then the reconciliation. What `check` throws
    * refuses the installation, and then nothing of the unit exists: neither what `check` wrote of the record nor
    * anything of the directory. Of two installations one takes effect after the other, its `check` reading the record
    * the earlier one left, or one fails with the store's `conflict-with-writer`
    * (`ponygirls.auth.AccountStore.installDeclared`). */
  def declared(check: (DeclaredIdRecords, BlabberAuth) => Unit): DeclaredInstallation[BlabberAuth]
  /** The record of declared ids as the installations that ended left it, read in a unit of work that only reads:
    * every id ever installed, with whether it is recorded as removed; one state of the store. */
  def declaredIds: IO[Map[String, Boolean]]
  /** The index of the messages for the embedding worker, on the capacity of [[background]]: its jobs, leases and
    * vectors. None where the storage has no embedding profile; then nothing is embedded and search is by words. */
  def index: Option[RetrievalStore]
  /** What the store keeps for the Models view of the dashboard ([[ModelMeasurements]]); none where the store keeps no
    * readings of the models. PostgreSQL keeps them. The ClickHouse storage gives none, because the readings' store
    * for that engine is not built, and the in-memory composition gives none: a server on such a store has no Models
    * view, which is no recorder, no loop and no route, and says so at its start. */
  def models: Option[ModelMeasurements]
  /** Brings the store to the layout this binary reads, of the chat data, the accounts and the index, or verifies it:
    * a layout this binary does not know is refused. Repeating it changes nothing. */
  def migrate: IO[Unit]
}

/** What a serving process asks of a storage for the Models view of the dashboard (`ponygirls.retrieval.ModelsPlane`,
  * `ponygirls.retrieval.ModelReadingsWriter`; `blabber.ServingModels` composes them): where the readings of the
  * server's model calls and of its index are kept, the history of the index's record of manifests
  * ([[StoreOpening]]), and the state of the index. The contracts are those of the shared types the members answer
  * with; the failures of the store are those of every unit of work of the storage. */
trait ModelMeasurements {
  /** The stored readings for the answers of the view: units of work that only read, on the capacity requests share. */
  def readings: ModelReadingsStore
  /** The same readings for the loop that writes them, once a minute: its units of work run on the capacity of
    * [[BlabberStorage.background]], so that no request waits for capacity behind them. */
  def recording: ModelReadingsStore
  /** The adoptions of the index's record of manifests, the last one first, in a unit of work that only reads. */
  def adoptions: AdoptionHistory
  /** The state of the index for the loop, at the instant `clock` gives: the messages the index is to hold (those
    * whose sender's account has its messages indexed and whose retention has not ended, whatever profile they were
    * last projected for), those of them embedded under the storage's profile, those returned by a failed attempt
    * and those that wait. It runs on the capacity of [[BlabberStorage.background]], and the store ends its statement
    * at the loop's own wait (`ModelReadingsWriter.ProbeDeadline`). Of a storage with an embedding profile only (else
    * `config`): a server without an endpoint has no loop to give it to. */
  def probe(clock: IO[Instant]): IndexProbe
}
