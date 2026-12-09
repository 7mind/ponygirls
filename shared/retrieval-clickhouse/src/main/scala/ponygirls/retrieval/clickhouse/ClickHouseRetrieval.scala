package ponygirls.retrieval.clickhouse

import cats.effect.IO
import java.time.Instant
import java.util.concurrent.atomic.{AtomicLong, AtomicReference}
import ponygirls.clickhouse.{ClickHouseEngine, ClickHouseFailure, ReadView, StagedTable, WriteView}
import ponygirls.retrieval.{CandidatePolicy, IndexProbe, IndexState, RetrievalChecks, RetrievalError, RetrievalMode, RetrievalProfile, RetrievalReads, RetrievalStore, RetrievalUnit, WorkClaim}
import ponygirls.runtime.RuntimeFailure
import ponygirls.storage.StorageFailure
import scala.concurrent.duration.*

/** Where an account-controlled index finds the accounts' indexing preferences: rows of the service's `control` table
  * that the service's account adapter writes. What `IndexingPreferenceSql.allowsAllSql` and `epochSql` are to the
  * PostgreSQL index. This type is all the index knows of the account adapter: the service that wires both gives it.
  *
  * '''The rows.''' One kind, keys that begin with `prefix`, at most one row for an account: the row of the account
  * `owner` has the key `prefix + key(owner)`. '''A missing row''' is an account that has made no choice: the service's
  * default (`defaultEnabled`) decides for it, and its epoch is 0. A deleted row is a missing row.
  *
  * '''How they are read.''' Never `control` by its name. The index declares the rows as a table of its own statements
  * through the engine's entry point (`ReadView.select`, a `SnapshotTable(name, kind, prefix)`), in the unit of work
  * that asks. So it reads of each key the newest version at that unit's snapshot, with the unit's own writes, and no
  * deleted row: a preference committed before the unit opened decides, one committed later does not, and a unit that
  * writes commits only if nothing was committed since its snapshot. Scope, counts, `pending`, the due job and every
  * check of a claim read the preferences in the statement that answers, or in the same unit.
  *
  * '''The two expressions.''' `enabled` and `epoch` are ClickHouse expressions that the index evaluates on one
  * preference row at a time, as `SELECT (enabled) AS setting, (epoch) AS epoch FROM <the rows>`. They may name the
  * columns of such a table, without a qualifier, and nothing else: `key String`, `body String`, `s1 String`,
  * `s2 String`, `n1 Int64`, `n2 Int64`, `t1 Int64` (microseconds since the epoch), `a1 Array(String)`,
  * `a2 Array(String)`. No other table, no subquery, no parameter, no function of the server's clock or of chance.
  *  - `enabled`: a number or `NULL`. 1: the account's row allows indexing. 0: it refuses. `NULL`: the row leaves the
  *    choice to the service's default, exactly as a missing row does. An administrator's override is before the
  *    account's own choice: over a row that keeps both, `coalesce(<override>, <choice>)`.
  *  - `epoch`: an integer of at most 64 bits, 0 or more, that grows at each change of what the account effectively
  *    allows and never falls (the account library's `IndexingPreference.epoch`). The fence of a claim is the sum of
  *    its source's owners' epochs.
  * They are part of the adapter's wiring, written by whoever writes the account adapter: they are spliced into
  * statements and must never come from a request.
  *
  * @param kind the kind of the preference rows
  * @param prefix the beginning of their keys
  * @param key the rest of an account's key. It must be injective on account ids (two ids, two keys: the index keeps
  *   these keys with a source and with a publication, never the ids, and decides by comparing them; with one key for
  *   two accounts each would decide for the other's content), the same for the same id for ever (a key that changes
  *   leaves what was attributed under the earlier one to nobody), and made of `A-Z a-z 0-9 _ -` (it travels in
  *   parameters; a digest of the id does all three, as `IndexingPreferenceSql.ownerKey` is one)
  * @param enabled see above
  * @param epoch see above
  * @param defaultEnabled the service's default for an account that has made no choice (`IndexingPolicy.defaultEnabled`)
  */
final case class PreferenceRows(kind: String, prefix: String, key: String => String, enabled: String, epoch: String, defaultEnabled: Boolean)

/** The retrieval index of one namespace on the ClickHouse storage engine (`shared/clickhouse-runtime`): the whole of
  * [[RetrievalUnit]] over a view of the engine, as `PostgresRetrieval.on(connection)` is over a connection.
  *
  * '''How it is used.''' [[on]] and [[reads]] take part in the unit of work their view was obtained in and open none
  * of their own: a service that commits its own rows with a projection puts both into one unit of the engine.
  * [[units]] is the index as a [[RetrievalStore]] for code with units of its own (the indexing worker). [[tables]]
  * are the staged tables the index reads and writes: the service creates them with the engine's `createTables`,
  * which is repeatable. Its rows in `control` use the table's typed columns and have a layout with a number
  * ([[ClickHouseRetrieval.Layout]]), which [[migrate]] brings a namespace to and records.
  *
  * '''What it stores''' ([[Names]] has the name space). In `control`, per source: its head and scope
  * (`retrieval.source`), the indexing job of its head (`retrieval.job`), one row for each `accept` of that job
  * (`retrieval.accepted`), its publication (`retrieval.publication`); and, while that job can be claimed, the job's
  * row of the queue (`retrieval.due`), which is all a claim reads to find its job. In staged tables: chunks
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
  * the server bounds (`http_max_uri_size`, 1 MiB by default): a source id, a chunk of a page. The port bounds a
  * source id (`RetrievalChecks.MaxSourceIdBytes`), so the key of a source is the namespace's key and at most 10 923
  * letters, far within what the engine takes of a key (131 072 bytes as it travels): a longer id is `invalid` before
  * anything is sent, and a call that reads the rows of many sources together asks for the keys of ids only. One
  * answer is bounded by the engine's answer bound: a page of hits, a page of a claim's chunks. Rows that nothing
  * names any more (replaced chunks, vectors of refused or superseded work, earlier versions of rows) stay until the
  * engine collects them, which it does not yet (the design's 5.8).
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

  private val queueFloor = new AtomicReference(Bound(0L, 0L))
  private val layoutAt = new AtomicLong(Long.MaxValue)
  /** A head below which the queue of this index's profile holds no row, now and from now on ([[Queue]] says why a
    * bound that was once true stays true): a claim declares the queue from it on. 0 until a unit of [[units]] with
    * a claim, or the look of the store's own claim, has ended well: then the claim reads the whole queue, once. It
    * is what this object has seen and is kept nowhere else; another object over the same namespace has its own. It
    * is the head of the oldest row that is left: while a job stays unfinished (its owner refuses, its source expired
    * and was not purged, it fails on every attempt), the bound stays at that job's row, and every claim reads all
    * that was put after it, with every version the table still holds. The look of the store's own claim reads the
    * same, in a unit that only reads.
    *
    * The bound is kept with the head of the state it was learned at ([[Bound]]), and is a bound for the states at
    * that head and after it only: a unit asks for it by its own head ([[floorAt]]). */
  private[clickhouse] def floor: Long = queueFloor.get.floor
  /** The bound a unit whose state is at `head` may declare the queue from: the bound this object holds where it
    * was learned at a state not later than that unit's, and 0, the whole queue, otherwise.
    *
    * Why the unit's own head decides, and not when the unit asks. A bound says that no row of the queue has a key
    * below it. It was learned by a unit that ended well, in the state at that unit's head (`at`): the committed state
    * as it was for a look, and for a unit that writes too, since one that took a row out of the queue before it asked
    * leaves no bound ([[RetrievalViews.learned]]). The states of the store are one chain: the state at a later head
    * holds every unit of the state at an earlier one, in the order of their slots, and nothing that was committed is
    * taken back. So in a state at `at` or after it no row lies below the bound: those that lay there were deleted by
    * then, a deleted key is never written again, and every row put since is under the head of a unit that landed
    * after `at`, which is `at` or more and so not below the bound ([[Queue]]). A second engine on the database
    * changes none of this: all it can do is land units in later slots of the same chain, whose rows of the queue are
    * under their own heads. But the state at an earlier head can hold rows below the bound, those that were deleted
    * between the two heads. A unit of this process that opened before the bound was learned and asks the queue after
    * it (a look beside another poll's look; a unit that waited for its statement while a look ended) must not declare
    * the queue from it: it would pass over a job that its own state holds and answer that nothing is due, when a
    * job was due at its state and at every state since. It asks the whole queue, which is always right. */
  private[clickhouse] def floorAt(head: Long): Long = {
    val held = queueFloor.get
    if (head >= held.at) held.floor else 0L
  }
  /** Whether a unit whose state is at `head` may take the namespace for laid out as this binary writes it without
    * reading that itself: a unit of [[units]] that ended well, the look of the store's own claim among them, found
    * it so at a state not later than that unit's. The layout is kept with the head it was found at, for the reason
    * the bound of the queue is ([[floorAt]]): once a namespace is laid out it stays so in every later state (no
    * process of an earlier binary writes it afterwards, [[migrate]]), but an earlier state can be of layout 1, when
    * `migrate` ran between the two. A unit that opened before the migration and asks after another unit has found
    * the layout must read its own: its state holds jobs without a row of the queue, which its claim would pass over
    * without the refusal that names `migrate`. */
  private[clickhouse] def verifiedAt(head: Long): Boolean = head >= layoutAt.get
  /** Takes what a unit found once the unit has ended well: only then is the state it read, with what it wrote, a state
    * of the store. A unit that failed may have read its own deletes, which no other unit will ever see. A unit that
    * only reads found it at its snapshot, which is a state of the store whatever committed meanwhile: an older state
    * than a later unit's, perhaps, so the greater of two bounds is kept, with the head it was learned at (a bound
    * learned at a later state is not the smaller one: bounds only grow along the chain). */
  private[clickhouse] def keep(found: Learned): Unit = {
    found.floor.foreach(bound => queueFloor.accumulateAndGet(bound, (held, seen) => if (seen.floor > held.floor) seen else held))
    found.laidOut.foreach(head => layoutAt.accumulateAndGet(head, (held, seen) => math.min(held, seen)))
  }

  /** The index inside the caller's unit of work: every call reads and writes through `view` and takes part in that
    * unit. Nothing here opens or ends a unit. A unit that relied on a claim's lease and is refused by the server once
    * the lease has ended fails with the engine's `lease-ended`, which is the port's `stale-claim` ([[units]] says so
    * for its own units; a caller with units of its own maps it the same way). */
  def on(view: WriteView): RetrievalUnit = new RetrievalWrites(this, view)

  /** One unit's part of laying the namespace out, inside a unit of the caller: for a service that records a layout
    * of its own in the same unit. Nothing where the namespace's layout row has this binary's number
    * ([[ClickHouseRetrieval.Layout]]), `config` where it has another. Else it reads a page of the namespace's jobs
    * from the key `beyond` on (1 000 jobs, with their sources' rows by ranges of keys) and gives each unfinished job
    * of layout 1 its row of the queue; the unit of the last page writes the layout's row. Returns the key the
    * caller's next unit goes on beyond, None once the namespace is laid out. A unit writes two rows for a job at the
    * most: 2 000 row versions, far within the engine's bound of a unit. */
  def migrate(view: WriteView, beyond: Option[String]): Option[String] = new RetrievalWrites(this, view).layOut(beyond)
  /** Brings the namespace's rows to the layout this binary writes, in units of `engine`, one for each 1 000 jobs:
    * what a service calls at its start, after `createTables`. Layout 2 has, for each job that can be claimed, a row
    * of the queue; a namespace written by an earlier binary (layout 1) holds jobs without one, which no claim would
    * ever find. Each such job, queued, claimed or returned with a back-off, gets its row here from its own row and
    * its source's; a finished or superseded job needs none. The last unit records the number.
    *
    * Repeatable. A namespace that has the number costs one read. After an interruption the step begins again and
    * passes over the jobs it has given their rows. It may run beside units of this binary that write the namespace:
    * every unit is isolated, and one that loses its slot fails `conflict-with-writer` and may be made again.
    *
    * '''Never beside an earlier binary.''' Every process of the earlier binary is stopped before this call is first
    * made, and none is started afterwards: a service's managed units do that, and by hand it is the operator's
    * rule. A service's own layout number keeps an earlier binary from starting (Haystack's); nothing stops one
    * that already runs. Such a process leaves jobs without a row of the queue, which no claim finds and no call
    * reports (they stay `pending` in the queries that have them in scope), and rows of the queue that no job
    * names, on which every claim fails with the invariant's message. Nothing in this adapter repairs such a store:
    * this call finds the layout's row and reads no job, and neither a purge nor a new head removes a row that no
    * job names.
    *
    * `config` for a namespace whose layout row has another number than this binary's: a later binary wrote it. */
  def migrate(engine: ClickHouseEngine): IO[Unit] = {
    def from(beyond: Option[String]): IO[Unit] = engine.write(migrate(_, beyond)).flatMap(next => if (next.isEmpty) IO.unit else from(next))
    from(None)
  }
  /** As [[on]], for a unit of the caller that only reads: the view has no call that writes. */
  def reads(view: ReadView): RetrievalReads = new RetrievalViews(this, view)

  /** The state of the index at `now`, for the models' readings: `MemoryRetrieval.indexState` states the four
    * numbers, and this is the same call on ClickHouse, in the caller's unit. It is no call of the port. One statement
    * at the unit's state ([[RetrievalStatements.state]]), which the server ends at the engine's bound of every
    * statement; nothing is written. `config` for an index without a profile. */
  def indexState(view: ReadView, now: Instant): IndexState = new RetrievalViews(this, view).indexState(now, None)
  /** The index's probe for a writer loop of the models' readings: each `state` is [[indexState]] at the instant
    * `clock` gives, in one unit of `engine` that only reads, which does not wait for the writers' queue. `deadline`
    * is the statement's own bound (`SnapshotQuery.within`), sent in whole milliseconds: the server
    * ends a statement that has run that long, and the probe fails `unit-too-long`. The bound is of that statement:
    * the unit's opening read comes before it under the engine's own bound of every statement, so a probe that its
    * caller gave up can keep the server working for that read and then for up to `deadline`. A mounting service gives the loop's own wait (`ModelReadingsWriter.ProbeDeadline`). It answers
    * numbers or fails, never None. `config` for an index without a profile (a service without an embedding block
    * gives `IndexProbe.none`) and for a deadline that is not at least a millisecond and whole milliseconds to the
    * microsecond; what a deadline has below a microsecond is dropped, which never makes the bound longer. A deadline
    * beyond what `engine` lets a statement run is refused by the engine at each probe, before anything is sent. */
  def probe(engine: ClickHouseEngine, clock: IO[Instant], deadline: FiniteDuration): IndexProbe = {
    RetrievalChecks(profile.nonEmpty, "config", IndexState.NoProfile)
    RetrievalChecks(deadline >= 1.milli && deadline.toMicros % ClickHouseRetrieval.MicrosPerMilli == 0, "config", "the probe of an index needs a deadline of whole milliseconds, at least one")
    val index = this
    new IndexProbe {
      def state: IO[Option[IndexState]] = clock.flatMap(now => engine.read(view => Some(new RetrievalViews(index, view).indexState(now, Some(deadline)))))
    }
  }

  /** The index as a store: each unit of work is one unit of `engine`, a unit that only reads one that does not wait for
    * the writers' queue. A unit with a claim that ended well leaves this object what it found of the queue
    * ([[floor]]) and of the namespace's layout, so the next claim reads less.
    *
    * '''The store's own claim''' (`RetrievalStore.claim`, the indexing worker's poll) looks before it claims. A unit
    * that only reads asks what a claim asks first ([[RetrievalViews.due]]: the claim's refusals, then the claim's
    * statement over the queue, at that unit's snapshot and the server's clock of its opening read) and leaves this
    * object what it found, as a unit with a claim does. Where it found no job due, the call answers None: it sent
    * nothing through the writers' queue, whatever the queue holds, and waited for no unit that writes. Where it found
    * one, a unit that writes makes `claim`, which decides again at its own state: it takes the first due job by id
    * that it finds itself, which is another one when the job the look found was claimed, finished or withdrawn
    * meanwhile, or none. So a claim costs the look more than a claim in a unit of the caller does (an opening read
    * and the statement, outside the queue), and nothing is ever claimed on what the look saw. A job that becomes due
    * after the look's opening read is found by the next call.
    *
    * Failures. The four classes every storage port names reach the caller as the engine raises them
    * (`ponygirls.storage.StorageFailure`). The engine's `lease-ended` is no failure of the store: a unit that relied on
    * a claim's lease was refused because the lease had ended, and it fails `stale-claim`. The engine's
    * `store-unavailable` and `store-fault` and the failures of its admission are passed on as they are; nothing of such
    * a unit exists, which is more than the port's "outcome unknown" demands of a caller. `failureCode` names all of
    * them. */
  def units(engine: ClickHouseEngine): RetrievalStore = units(engine, IO.unit)
  /** [[units]] with an effect between the two units of a claim that found a job due: it runs after the look has
    * ended and before the unit that writes is asked for, and not at all where the look found none. A service's store
    * has none; the suites put another writer there. */
  private[clickhouse] def units(engine: ClickHouseEngine, found: IO[Unit]): RetrievalStore = units(engine, found, () => ())
  /** The same, with what a suite does inside the look of a claim as well: `opened` runs in the look's unit, after its
    * opening read and before it asks the queue. */
  private[clickhouse] def units(engine: ClickHouseEngine, found: IO[Unit], opened: () => Unit): RetrievalStore = {
    val index = this
    new RetrievalStore {
      def namespace: String = index.namespace
      def controlsIndexing: Boolean = index.controlsIndexing
      def unit[A](work: RetrievalUnit => A): IO[A] = engine.write { view =>
        val unit = new RetrievalWrites(index, view)
        (work(unit), unit)
      }.map { (result, unit) => index.keep(unit.learned); result }.adaptError(ClickHouseRetrieval.refused)
      def read[A](work: RetrievalReads => A): IO[A] = engine.read(view => work(index.reads(view))).adaptError(ClickHouseRetrieval.refused)
      def claim(leaseSeconds: Int, now: Instant): IO[Option[WorkClaim]] = engine.read { view =>
        opened()
        val look = new RetrievalViews(index, view)
        (look.due(leaseSeconds, now), look.learned)
      }.adaptError(ClickHouseRetrieval.refused).flatMap { (due, learned) =>
        index.keep(learned)
        if (due) found *> unit(_.claim(leaseSeconds, now)) else IO.pure(None)
      }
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
  private val MicrosPerMilli = 1000L
  /** The production candidate window. */
  val CandidatesPerLeg: Int = CandidatePolicy.candidatesPerLeg
  /** Every kind the index writes in a service's `control` table: a store that holds no row of them holds nothing of
    * an index, whatever its staged tables hold (a staged row is read only through such a row). */
  val Kinds: Vector[String] = Vector(Names.Source, Names.Job, Names.Accepted, Names.Publication, Names.Due, Names.Layout, Names.Rule)
  /** The layout of the index's rows in `control` that this code reads and writes, a number for each namespace
    * (`retrieval.layout`, under the namespace's key). Layout 2: a job that can be claimed has a row of the queue
    * (`retrieval.due`), which its own row names, and a claim reads the queue alone. Layout 1 was the four kinds
    * without the queue; no row recorded it, and a job of it is known by its body, which names no row of the queue.
    * [[ClickHouseRetrieval.migrate]] brings a namespace from 1 to 2. A namespace that this code began has no
    * layout row until `migrate` is called for it, and needs none: it holds no job of layout 1. */
  val Layout: Int = 3
  /** What a claim is refused with (`config`) in a namespace that holds jobs of layout 1. */
  val EarlierLayout = "the retrieval index holds jobs of an earlier layout, which no claim would find: run migrate with this binary first"
  /** What `migrate` and a claim are refused with (`config`) in a namespace of another layout than this binary's. */
  val OtherLayout = "incompatible retrieval layout: rebuild the retrieval namespace from authoritative projections"
  /** What the engine's refusal of a block whose lease had ended is to a caller of the port. */
  private val refused: PartialFunction[Throwable, Throwable] = {
    case ClickHouseFailure(ClickHouseFailure.Kind.LeaseEnded, _) => RetrievalError("stale-claim", "retrieval claim no longer current")
  }
}
