package chronicle.storage.clickhouse

import chronicle.storage.transfer.{Refusal, TransferFailure}
import chronicle.storage.transfer.Manifest.{Key, rangeOf}
import ponygirls.clickhouse.{EngineConfig, SnapshotQuery, StagedRow, StagedTable, WriteView}
import ponygirls.retrieval.*
import ponygirls.retrieval.clickhouse.ClickHouseRetrieval

/** The search-index life of one source, installed on the target as its native history: the source's life number is
  * not a value to store but a count of the open and detach cycles that PostgreSQL ran, and the target runs them.
  *
  * One life is one writing unit: every cycle, the final open and the settling of the work the cycles queue commit
  * together or not at all. A cycle is an open, a detach (which queues one empty task for the namespace's collector)
  * and the three collector calls that settle that task: the collector sweeps the stage, description and version
  * kinds of the detached life in turn, and an empty life has nothing in any of them. Nothing is looped until
  * "idle": the namespace's backlog is zero before the first cycle and after each one, and each call must be
  * progress that reclaimed nothing, else the unit is aborted and stores nothing. The queue is first in, first out,
  * so a unit settles its own task only if the queue was empty; that holds on a reserved target because every
  * expectation, which is the only writer of a life, precedes every installation and omission. */
private[clickhouse] object ClickHouseTransferSearchLives {
  /** The most advances of one life that a unit replays: a limit, measured once, and one more is refused `Limit` at
    * preflight, whole, before any reservation. It is the joint scope's own ceiling of switches (one for each detach).
    * Measured on 14 December at host load 33 to 41, with earlier advanced lives (37 cycles) already in the namespace:
    * the unit of the largest life took 3.9 s of the engine's 60 s unit, 413 statements, the longest 34 ms, and 26 row
    * versions with the control's own (20 of them the life's: its row, the collector's checkpoint, the head's
    * deletion and the sixteen queue tasks' deletions); the same life alone took 4.0 s and 384 statements.
    * Physical reads were not measured, and a namespace can hold more earlier lives than the measured one did.
    * An epoch never decreases, so an archive above it cannot be made transferable by any action of the operator. */
  val Cap: Int = 16
  /** The collector calls that settle one empty detach. */
  val Settling: Int = 3

  private def refuse(k: Key, code: Refusal): Nothing = throw TransferFailure(code, Some(k.kind), Some(rangeOf(k)))
  private def need(k: Key, ok: Boolean, code: Refusal): Unit = if (!ok) refuse(k, code)

  /** States the namespace's backlog: `items` tasks, and the refusal otherwise. A priced run cannot read it. */
  type Backlog = (RetrievalUnit, Long, Refusal) => Unit

  private def idle(k: Key): Backlog = (u, items, code) => need(k, u.collectionBacklog.items == items, code)
  private val unread: Backlog = (_, _, _) => ()

  private def replay(u: RetrievalUnit, session: String, life: Incarnation, k: Key, backlog: Backlog): Unit = {
    need(k, life.epoch > 0L && life.epoch <= Cap.toLong, Refusal.Limit)
    need(k, u.incarnation(session) == Incarnation.Initial && u.manifestHead(session).isEmpty, Refusal.TargetChanged)
    backlog(u, 0L, Refusal.TargetChanged)
    var at = Incarnation.Initial
    while (at.epoch < life.epoch) {
      val open = Incarnation(at.epoch, true)
      need(k, u.createIncarnation(session, at)(true) == open, Refusal.ManifestMismatch)
      u.purgeManifest(session, open)
      at = Incarnation(at.epoch + 1L, false)
      need(k, u.incarnation(session) == at && u.manifestHead(session).isEmpty, Refusal.ManifestMismatch)
      backlog(u, 1L, Refusal.ManifestMismatch)
      (0 until Settling).foreach { _ =>
        val cursor = u.collectionCheckpoint
        need(k, u.collectManifest(cursor) == ManifestCollection(cursor + 1L, true, 0), Refusal.ManifestMismatch)
      }
      backlog(u, 0L, Refusal.ManifestMismatch)
    }
    if (life.live) need(k, u.createIncarnation(session, at)(true) == Incarnation(at.epoch, true), Refusal.ManifestMismatch)
    need(k, u.incarnation(session) == life && u.manifestHead(session).isEmpty, Refusal.ManifestMismatch)
  }

  private def establish(index: ClickHouseRetrieval, w: WriteView, session: String, life: Incarnation, k: Key, backlog: Backlog): Unit = {
    need(k, life != Incarnation.Initial, Refusal.InvalidRecord)
    if (life == Incarnation(0L, true)) {
      val u = index.on(w)
      need(k, u.incarnation(session) == Incarnation.Initial && u.manifestHead(session).isEmpty, Refusal.TargetChanged)
      need(k, u.createIncarnation(session, Incarnation.Initial)(true) == life, Refusal.ManifestMismatch)
    } else ClickHouseRetrieval.joint(w)(j => replay(j.view(index), session, life, k, backlog))
  }

  /** In the committing unit: the life `life` of `session`, from a source that holds none. */
  def install(index: ClickHouseRetrieval, w: WriteView, session: String, life: Incarnation, k: Key): Unit =
    establish(index, w, session, life, k, idle(k))

  /** A projection of a unit for pricing: no SQL (so the backlog is not read), the widest clock the queue's origin
    * can carry. It is a price, never a witness that a unit settled. */
  def projection(scratch: ClickHouseTransferAuthority.Scratch): WriteView = new WriteView {
    export scratch.{maxAnswerBytes, unitLimits, get, getAll, range, put, delete, attempt, relyOnLease, record, staging}
    def select[A](q: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] = scratch.select(q)(decode)
    def head: Long = 0L
    def stamp: Long = Long.MaxValue / 1000L
    def staged(table: StagedTable, namespace: String, source: String, id: String, from: Long, limit: Int): Vector[StagedRow] =
      scratch.staged(table, namespace, source, id, from, limit)
  }

  /** The replay on a pricing view, so that what follows it (an installation) starts from the life it requires. */
  def seed(index: ClickHouseRetrieval, w: WriteView, session: String, life: Incarnation, k: Key): Unit =
    establish(index, w, session, life, k, unread)

  /** The rows of the same replay as the control's unit records them (every key once, deletions included). */
  def price(index: ClickHouseRetrieval, config: EngineConfig, session: String, life: Incarnation,
    k: Key): ClickHouseTransferKindSeam.Cost = {
    val changes = new TransferChanges(projection(new ClickHouseTransferAuthority.Scratch(config.units, config.maxAnswerBytes, Vector.empty)), () => ())
    seed(index, changes, session, life, k)
    val largest = changes.changedRows.iterator.map(RawFiles.maxControlLine).maxOption.getOrElse(0L)
    ClickHouseTransferKindSeam.Cost(changes.versions - 1L, changes.bytes - Measure.HeaderBytes, largest, 0L, 0L, Vector.empty, 1, Set.empty, 0)
  }
}
