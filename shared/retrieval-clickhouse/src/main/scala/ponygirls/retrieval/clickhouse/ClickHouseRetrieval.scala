package ponygirls.retrieval.clickhouse

import cats.effect.IO
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ReadView, StagedTable, WriteView}
import ponygirls.retrieval.{CandidatePolicy, RetrievalChecks, RetrievalError, RetrievalMode, RetrievalProfile, RetrievalReads, RetrievalStore, RetrievalUnit}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailure

/** Where an account-controlled index finds the accounts' indexing preferences: rows of the service's `control` table
  * that the service's account adapter writes, read by the index in its own statements, at the snapshot of the unit of
  * work that asks. What `IndexingPreferenceSql` is to the PostgreSQL index.
  *
  * An account has at most one such row; an account without a row has made no choice and has epoch 0.
  *
  * @param kind the kind of the preference rows
  * @param prefix the beginning of their keys: the row of an account has the key `prefix + key(account)`
  * @param key the rest of an account's key: the same for the same account id, another for another, made of
  *   `A-Z a-z 0-9 _ -` (a digest of the id, as `IndexingPreferenceSql.ownerKey` is). The index keeps these keys with a
  *   source and with a publication, never the ids
  * @param enabled a ClickHouse expression over the columns of a preference row (`key`, `body`, `s1`, `s2`, `n1`, `n2`,
  *   `t1`, `a1`, `a2`): 1 when the account's own row allows indexing, 0 when it refuses, `NULL` when it leaves the
  *   choice to the service's default (an administrator's override before the account's own choice)
  * @param epoch such an expression for the row's epoch, an integer that grows at each change of what the account
  *   effectively allows and never falls
  * @param defaultEnabled the service's default for an account that has made no choice
  *
  * The two expressions are part of the adapter's wiring, written by whoever writes the account adapter: they are spliced
  * into statements and never come from a request. */
final case class PreferenceRows(kind: String, prefix: String, key: String => String, enabled: String, epoch: String, defaultEnabled: Boolean)

/** The retrieval index of one namespace on the ClickHouse storage engine (`shared/clickhouse-runtime`): the whole of
  * [[RetrievalUnit]] over a view of the engine, as `PostgresRetrieval.on(connection)` is over a connection.
  *
  * '''How it is used.''' [[on]] and [[reads]] take part in the unit of work their view was obtained in and open none
  * of their own: a service that commits its own rows with a projection puts both into one unit of the engine.
  * [[units]] is the index as a [[RetrievalStore]] for code with units of its own (the indexing worker). [[tables]]
  * are the staged tables the index reads and writes: the service creates them with the engine's `createTables`,
  * which is repeatable. One view of a unit of work per namespace: what a second view of the same unit wrote is read
  * through the engine like everything else, so two views do not disagree, but nothing is gained by them.
  *
  * '''What it stores''' ([[Names]] has the name space). In `control`, per source: its head and scope
  * (`retrieval.source`), the indexing job of its head (`retrieval.job`), one row for each `accept` of that job
  * (`retrieval.accepted`), its publication (`retrieval.publication`). In staged tables: chunks
  * (`retrieval_chunks`, with the server's text index over their words; `retrieval_parked` for parked heads, in no
  * index) and vectors (`retrieval_vectors_<dimensions>`). A staged row is read only through a row of `control` that
  * names its stage: a head names the stage of its chunks, an `accepted` row the stage of its vectors, a publication
  * the stage of the chunks it was built from and the stages of its `accepted` rows.
  *
  * '''The port's guarantees, and how each is kept.'''
  *  - ''One unit, one state.'' Every call reads the state at the head its unit opened at and sees its unit's own
  *    writes; every write of the unit lands in one block or not at all (the engine).
  *  - ''At most one current claim of a job.'' A claim is the job's row with a greater fence and a lease on the
  *    server's clock (`view.stamp`). Every call with a claim reads the source and the job at the unit's head and
  *    compares epoch, version, chunks, profile, eligibility, expiry, the owners' preferences, fence, run and lease;
  *    one that writes commits relying on that lease, so the server refuses its block once the lease has ended, and
  *    the engine refuses it when anything was committed since the unit's head. Between the check and the write
  *    nothing can change.
  *  - ''A stale claim writes nothing.'' The vectors of an `accept` are staged under a stage of that call. They are
  *    visible only through the `accepted` row the same unit commits; a unit that is refused leaves rows under a stage
  *    nothing names, which no read reaches (the design's 5.6).
  *  - ''A publication is all or nothing.'' It is one row that names stages; nothing is copied.
  *  - ''Scope before every limit, count and `pending`.'' Scope is evaluated in the statement that ranks, over the
  *    sources' rows at the unit's head, before any candidate is taken.
  *
  * '''Search rules of this store''' (the port leaves them to the store, owner decision Q254).
  *  - ''Words:'' [[Words]], rule `words-v1`: every word of the text, folded, no stemming, no query syntax; a chunk's
  *    score is the number of its words that are words of the text.
  *  - ''The semantic leg is exact:'' a scan of every vector that the publications in the query's scope name, in double
  *    precision over the single-precision components. No approximate index is used and no source is missed; the cost
  *    is that of reading those vectors (the design's 2.6).
  *  - ''Order:'' by score, then by the source's id in the port's order. Of a source's chunks with equal scores the
  *    first in the source's order is the hit; where a hybrid query ranks equal candidates, it takes them in the order
  *    of their sources and then of their chunks.
  *
  * '''Limits of this store.''' Text that travels as a parameter of a statement travels in the request line, which
  * the server bounds (`http_max_uri_size`, 1 MiB by default): a source id, a chunk of a page. One answer is bounded
  * by the engine's answer bound: a page of hits, a page of a claim's chunks. Rows that nothing names any more
  * (replaced chunks, vectors of refused or superseded work, earlier versions of rows) stay until the engine collects
  * them, which it does not yet (the design's 5.8).
  *
  * `candidatesPerLeg`: the candidate window of a leg of a semantic or hybrid query. `preferences`: the accounts'
  * indexing preferences; None for an index that is not account-controlled.
  */
final class ClickHouseRetrieval(val namespace: String, val profile: Option[RetrievalProfile], private[clickhouse] val candidatesPerLeg: Int,
  private[clickhouse] val preferences: Option[PreferenceRows]) {
  RetrievalChecks(candidatesPerLeg > 0, "config", "candidate window must be positive")
  RetrievalChecks.text(namespace, 128)
  profile.foreach(_.validate())
  val controlsIndexing: Boolean = preferences.nonEmpty
  private[clickhouse] val namespaceKey: String = Names.base64(namespace)
  private[clickhouse] val vectors: Option[StagedTable] = profile.map(configured => Names.vectors(configured.space.dimensions))
  private[clickhouse] val statements = new RetrievalStatements(namespaceKey, profile.map(_.id), vectors, candidatesPerLeg, preferences)
  private[clickhouse] def rankingLimit(mode: RetrievalMode): Int = if (mode == RetrievalMode.Hybrid) candidatesPerLeg * 2 else candidatesPerLeg

  /** The staged tables of the index: the chunks, the parked chunks and, with a profile, the vectors of its dimension. */
  val tables: List[StagedTable] = List(Names.Chunks, Names.Parked) ++ vectors

  /** The index inside the caller's unit of work: every call reads and writes through `view` and takes part in that
    * unit. Nothing here opens or ends a unit. A unit that relied on a claim's lease and is refused by the server once
    * the lease has ended fails with the engine's `lease-ended`, which is the port's `stale-claim` ([[units]] says so
    * for its own units; a caller with units of its own maps it the same way). */
  def on(view: WriteView): RetrievalUnit = new RetrievalWrites(this, view)
  /** As [[on]], for a unit of the caller that only reads: the view has no call that writes. */
  def reads(view: ReadView): RetrievalReads = new RetrievalViews(this, view)

  /** The index as a store: each unit of work is one unit of `engine`, a unit that only reads one that does not wait for
    * the writers' queue.
    *
    * Failures. The four classes every storage port names reach the caller as the engine raises them
    * (`ponygirls.storage.StorageFailure`). The engine's `lease-ended` is no failure of the store: a unit that relied on
    * a claim's lease was refused because the lease had ended, and it fails `stale-claim`. The engine's
    * `store-unavailable` and `store-fault` and the failures of its admission are passed on as they are; nothing of such
    * a unit exists, which is more than the port's "outcome unknown" demands of a caller. `failureCode` names all of
    * them. */
  def units(engine: ClickHouseEngine): RetrievalStore = {
    val index = this
    new RetrievalStore {
      def namespace: String = index.namespace
      def controlsIndexing: Boolean = index.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = engine.write(view => work(index.on(view))).adaptError(ClickHouseRetrieval.refused)
      def read[A](work: RetrievalReads => A): IO[A] = engine.read(view => work(index.reads(view))).adaptError(ClickHouseRetrieval.refused)
      def failureCode(error: Throwable): Option[String] = error match {
        case failure: StorageFailure => Some(failure.failureClass.code)
        case failure: ClickHouseFailure => Some(failure.code)
        case failure: RuntimeFailure => Some(failure.code)
        case _ => None
      }
    }
  }
}
object ClickHouseRetrieval {
  /** The production candidate window. */
  val CandidatesPerLeg: Int = CandidatePolicy.candidatesPerLeg
  /** What the engine's refusal of a block whose lease had ended is to a caller of the port. */
  private val refused: PartialFunction[Throwable, Throwable] = {
    case ClickHouseFailure(ClickHouseFailure.Kind.LeaseEnded, _) => RetrievalError("stale-claim", "retrieval claim no longer current")
  }
}
