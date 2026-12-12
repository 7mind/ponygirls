package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** PostgreSQL's opt-in execution policy for Manifest rank requests with Completed chunk windows. */
enum ManifestRankScan { case Exact, Approximate }

/** Routing thresholds on admitted compatible logical slots for an opted-in Manifest handle.
  * Neither threshold limits a complete ANN pass or an explicitly exact read. */
final case class ManifestCompletionBudget(selectiveExactSlots: Int,exactRescueSlots: Int) {
  RetrievalChecks(selectiveExactSlots>=PostgresCandidatePolicy.exactScanChunks && exactRescueSlots>=selectiveExactSlots,
    "config","invalid Manifest rank completion thresholds")
}

private[postgres] object RankCompletion {
  import Jdbc.*

  final case class Pick(publication: String,ordinal: Int)
  private val StatementTimeout="statement_timeout"
  private val MaxScanTuples="hnsw.max_scan_tuples"
  private val ScanMemory="hnsw.scan_mem_multiplier"
  private val IterativeScan="hnsw.iterative_scan"
  private val SearchWidth="hnsw.ef_search"
  private val WideTuples=1000000
  private val WideMemory=64
  private val WideMillis=5000L
  private val QueryCancelled="57014"
  private val firstSettings=List(IterativeScan -> "strict_order",SearchWidth -> PostgresCandidatePolicy.efSearch.toString,
    MaxScanTuples -> PostgresCandidatePolicy.maxScanTuples.toString,ScanMemory -> PostgresCandidatePolicy.scanMemoryMultiplier.toString)

  private def requireSnapshot(c: Connection): Unit = {
    val isolation=c.getTransactionIsolation
    RetrievalChecks(isolation==Connection.TRANSACTION_REPEATABLE_READ || isolation==Connection.TRANSACTION_SERIALIZABLE,
      "config","approximate Manifest rank requires REPEATABLE READ or SERIALIZABLE; READ COMMITTED does not pin the caller's snapshot")
  }

  /** The returned picks already represent logical slots of current compatible installs, not origins. */
  def rank(c: Connection,legSize: Int,time: ReadDeadline.Running)(count: Long => Long,
    exact: () => Ranked,requireIndex: () => Unit,scan: () => Vector[Pick],finish: Vector[Pick] => Ranked): Ranked =
    rank(c,legSize,time,None)(count,exact,requireIndex,_ => scan(),finish)

  def rank(c: Connection,legSize: Int,time: ReadDeadline.Running,budget: Option[ManifestCompletionBudget])(count: Long => Long,
    exact: () => Ranked,requireIndex: () => Unit,scan: Option[RankingRead.Observe] => Vector[Pick],
    finish: Vector[Pick] => Ranked): Ranked = withSavepoint(c,time) {
    requireSnapshot(c)
    val threshold=budget.fold(PostgresCandidatePolicy.exactScanChunks)(_.selectiveExactSlots).toLong
    val cap=budget.fold(threshold)(_.exactRescueSlots.toLong)
    val n=count(math.max(cap,legSize.toLong)+1L)
    val expected=math.min(n,legSize.toLong)
    val result=if(n<=threshold) exact()
    else {
      time.run(requireIndex())
      // Force pgvector to register its GUCs before capturing their values on a newly borrowed connection.
      time.run(exec(c,"SELECT vector_dims('[1]'::vector)"))
      val selected=withSettings(c,firstSettings,time) {
        val first=scan(None)
        budget match {
          case None =>
            val picks=if(first.size<expected) wide(c,time)(scan(None)) else first
            if(picks.size!=expected) incomplete()
            Some(picks)
          case Some(_) => if(first.size<expected) recoverableWide(c,time)(scan) else Some(first)
        }
      }
      selected match {
        case Some(picks) if picks.size==expected => finish(picks)
        case shortage if shortage.forall(_.size<expected) && budget.exists(b => n<=b.exactRescueSlots) => time.run(exact())
        case _ => incomplete()
      }
    }
    if(!result.legRows.contains(expected)) incomplete()
    result
  }(())

  private def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)

  private def wideTimeout(c: Connection,time: ReadDeadline.Running): Long = {
    val saved=time.run(one(c,s"SELECT (extract(epoch FROM current_setting('$StatementTimeout')::interval)*1000)::bigint")(_.getLong(1))).get
    val ceiling=if(saved==0L) WideMillis else WideMillis.min(saved)
    val remaining=time.remainingNanos.fold(ceiling)(ns => ceiling.min((ns-1)/1.millis.toNanos+1))
    time.check()
    // RankingRead further tightens each DECLARE/FETCH to the caller's remaining time.
    remaining
  }

  private def wideSettings(millis: Long): List[(String,String)] =
    List(StatementTimeout -> millis.toString,MaxScanTuples -> WideTuples.toString,ScanMemory -> WideMemory.toString)

  private def wide[A](c: Connection,time: ReadDeadline.Running)(run: => A): A = {
    val settings=wideSettings(wideTimeout(c,time))
    try withSettings(c,settings,time)(run)
    catch { case e: SQLException if e.getSQLState==QueryCancelled => time.check(); incomplete() }
  }

  private def recoverableWide[A](c: Connection,time: ReadDeadline.Running)(scan: Option[RankingRead.Observe] => A): Option[A] = {
    val millis=wideTimeout(c,time)
    var timedOut: SQLException=null
    val observe=RankingRead.Observe(millis,{
      // SQLSTATE alone cannot distinguish the server timer from a cancel request.
      case RankingRead.StreamFailure.Selection(e,elapsed,armed)
        if e.getSQLState==QueryCancelled && armed>0L && elapsed>=armed.millis.toNanos => timedOut=e
      case _ => timedOut=null
    })
    settingsScope(c,wideSettings(millis),time) {
      Some(scan(Some(observe))): Option[A]
    } { error =>
      // Match the observed statement failure only after a successful rewind, never failed cleanup.
      if((error ne timedOut) || error.getSuppressed.nonEmpty) throw error
      time.check()
      None
    }
  }

  private def withSettings[A](c: Connection,settings: List[(String,String)],time: ReadDeadline.Running)(run: => A): A =
    settingsScope(c,settings,time)(run)(e => throw e)

  private def settingsScope[A](c: Connection,settings: List[(String,String)],time: ReadDeadline.Running)(run: => A)(rewound: Throwable => A): A = {
    def set(name: String,value: String): Unit = { exec(c,"SELECT set_config(?,?,true)",name,value); () }
    val saved=time.run(settings.map { (name,_) => name -> one(c,"SELECT current_setting(?)",name)(_.getString(1)).get })
    savepointScope(c,time) {
      settings.foreach((name,value) => time.run(set(name,value)))
      run
    }(saved.foreach(set))(rewound)
  }

  private def withSavepoint[A](c: Connection,time: ReadDeadline.Running)(run: => A)(restore: => Unit): A =
    savepointScope(c,time)(run)(restore)(e => throw e)

  /** A failed phase can leave PostgreSQL aborted even if no cursor was opened or a previous one closed cleanly. */
  private def savepointScope[A](c: Connection,time: ReadDeadline.Running)(run: => A)(restore: => Unit)(rewound: Throwable => A): A = {
    time.check()
    val point=c.setSavepoint()
    def abandon(error: Throwable): Nothing = {
      try c.rollback() catch { case NonFatal(e) =>
        error.addSuppressed(e)
        try c.close() catch { case NonFatal(close) => error.addSuppressed(close) }
      }
      throw error
    }
    def rewind(error: Throwable): Unit =
      try { c.rollback(point); c.releaseSavepoint(point) }
      catch { case NonFatal(recovery) => error.addSuppressed(recovery); abandon(error) }
    val result=try time.run(run) catch { case NonFatal(error) => rewind(error); return rewound(error) }
    // Do not skip cleanup when the call deadline expires. If explicit restoration fails, the unit cannot continue.
    try restore catch { case NonFatal(error) => abandon(error) }
    try c.releaseSavepoint(point) catch { case NonFatal(error) => rewind(error); throw error }
    time.check()
    result
  }
}
