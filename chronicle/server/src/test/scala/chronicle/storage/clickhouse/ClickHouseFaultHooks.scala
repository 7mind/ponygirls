package chronicle.storage.clickhouse

import chronicle.*
import ponygirls.clickhouse.SnapshotQuery

trait ClickHouseFaultHooks { self: ClickHouseStore =>
  /** The double raises the class (as the in-memory store's does), around the storage's own unit of the operation
    * ([[StoreFaults]]), a part of a publication inside the unit of its record. This store has no last phase: a fault
    * of a part of it is refused, as PostgreSQL's fixture refuses a fault that no statement of an operation ends with. */
  def failing(fault: StoreFault): FaultNames = {
    fault.operation match { case StoreOperation.SearchEntries(_) => throw DomainError("test", "a publication on this store has no last phase"); case _ => () }
    faults.arm(fault)
    FaultNames(classOf[ClickHouseStoreFault].getName, None)
  }
}

/** What the double of a failing store reports as the origin of a failure it raised. */
final class ClickHouseStoreFault(operation: StoreOperation) extends RuntimeException(s"the ClickHouse store's double failed $operation")
/** A view of a unit that counts what the unit writes: how a double tells whether an operation's unit took anything. */
final class CountingView(inner: ponygirls.clickhouse.WriteView) extends ponygirls.clickhouse.WriteView {
  var changes = 0
  def unitLimits: ponygirls.clickhouse.UnitLimits = inner.unitLimits
  def maxAnswerBytes: Long = inner.maxAnswerBytes
  def head: Long = inner.head
  def stamp: Long = inner.stamp
  def get(kind: String, key: String): Option[ponygirls.clickhouse.Row] = inner.get(kind, key)
  def range(range: ponygirls.clickhouse.KeyRange): Vector[ponygirls.clickhouse.Row] = inner.range(range)
  def getAll(keys: Seq[(String, String)], ranges: Seq[ponygirls.clickhouse.KeyRange]): ponygirls.clickhouse.Found = inner.getAll(keys, ranges)
  def staged(table: ponygirls.clickhouse.StagedTable, namespace: String, source: String, stage: String, from: Long, limit: Int): Vector[ponygirls.clickhouse.StagedRow] =
    inner.staged(table, namespace, source, stage, from, limit)
  def select[A](query: SnapshotQuery)(decode: ponygirls.clickhouse.Record => A): Vector[A] = inner.select(query)(decode)
  def put(row: ponygirls.clickhouse.Row): Unit = { changes += 1; inner.put(row) }
  def delete(kind: String, key: String): Unit = { changes += 1; inner.delete(kind, key) }
  def relyOnLease(until: Long): Unit = inner.relyOnLease(until)
  def record(stage: ponygirls.clickhouse.Stage): String = inner.record(stage)
  def staging: ponygirls.clickhouse.Staging = inner.staging
  def attempt[A](work: => A): A = inner.attempt(work)
}
/** The faults a case asks of its ClickHouse store (ContractStore.failing): the double raises the class, as the
  * in-memory store's does, around the storage's own unit of the operation ([[UnitSeam]]). The next `times` units of
  * the operation that take something fail with a storage failure of the fault's class: a refused one inside the
  * unit, before its block, so that nothing of it exists; a lost one once the unit has committed. A unit that writes
  * nothing fails nothing, and a claim's unit only when it took a job, as in memory. The class is the case's: the
  * engine's own failures and how the storage classifies them are ClickHouseJobsTest's and ClickHouseIngestTest's. */
final class StoreFaults extends UnitSeam {
  private var armed = Option.empty[StoreFault]
  private var left = 0
  /** The operations whose unit has committed and whose caller is still to be told that it failed. */
  private val lost = new java.util.concurrent.ConcurrentLinkedQueue[(String, StoreFault)]
  def arm(fault: StoreFault): Unit = synchronized { armed = Some(fault); left = fault.times }
  private def name(operation: StoreOperation): Option[String] = operation match {
    case StoreOperation.Claim => Some(Units.Claim)
    case StoreOperation.Fail => Some(Units.Fail)
    case StoreOperation.ReserveAnnotation => Some(Units.ReserveAnnotation)
    case StoreOperation.RejectAnnotation => Some(Units.RejectAnnotation)
    case StoreOperation.HoldTransient => Some(Units.HoldTransient)
    case StoreOperation.HoldProvider => Some(Units.HoldProvider)
    case _ => None
  }
  private def failure(fault: StoreFault): StorageFailure = StorageFailure(fault.failureClass, None, new ClickHouseStoreFault(fault.operation))
  /** The armed fault of the operation `unit`, taken: one failure fewer is left. */
  private def taken(unit: String): Option[StoreFault] = synchronized {
    armed.filter(fault => left > 0 && name(fault.operation).contains(unit)).map { fault => left -= 1; fault }
  }
  def unit[A](unit: String, work: ponygirls.clickhouse.WriteView => A): ponygirls.clickhouse.WriteView => A = view => {
    val counted = new CountingView(view)
    // A claim, and the supersede that repairs the queue before it, read the job queue through the live-source
    // guard, which knows the store's own view only (LiveSources.capture): their work gets that view itself. A
    // claim's effect is read from its result below; no fault can be armed for a supersede.
    val result = work(if (unit == Units.Claim || unit == Units.ClaimPrefix || unit == Units.Supersede) view else counted)
    val took = result match { case claimed: Option[?] if unit == Units.Claim => claimed.nonEmpty; case _ => counted.changes > 0 }
    if (took) taken(unit).foreach(fault => if (fault.effect == FaultEffect.Refused) throw failure(fault) else { lost.add(unit -> fault); () })
    result
  }
  /** The unit runs on a thread of the engine and its operation answers on its caller's: the lost fault is kept
    * between the two under the operation's name. */
  /** A part of a publication is refused whole, inside its record's unit: nothing of it exists. */
  override def part(part: StagedPart): Unit = {
    def named(operation: StoreOperation): Boolean = (operation, part) match {
      case (StoreOperation.StagePassages(ordinal), StagedPart.Passages(ordinals)) => ordinals(ordinal)
      case (StoreOperation.StagePieces(ordinal), StagedPart.Pieces(ordinals)) => ordinals(ordinal)
      case _ => false
    }
    synchronized(armed.filter(fault => left > 0 && named(fault.operation)).map { fault => left -= 1; fault }).foreach(fault => throw failure(fault))
  }
  def left(unit: String): Unit = {
    val entries = lost.iterator
    var found = Option.empty[(String, StoreFault)]
    while (found.isEmpty && entries.hasNext) { val entry = entries.next(); if (entry._1 == unit && lost.remove(entry)) found = Some(entry) }
    found.foreach(entry => throw failure(entry._2))
  }
}
