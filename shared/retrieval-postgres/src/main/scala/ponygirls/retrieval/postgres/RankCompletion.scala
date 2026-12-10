package ponygirls.retrieval.postgres

import java.sql.{Connection,SQLException}
import ponygirls.retrieval.*
import scala.concurrent.duration.*
import scala.util.control.NonFatal

/** PostgreSQL's opt-in execution policy for Manifest rank requests with Completed chunk windows. */
enum ManifestRankScan { case Exact, Approximate }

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
  def rank(c: Connection,legSize: Int,filtered: Boolean,time: ReadDeadline.Running)(count: Long => Long,
    exact: () => Ranked,scan: () => Vector[Pick],integrity: () => Unit,finish: Vector[Pick] => Ranked): Ranked = withSavepoint(c,time) {
    requireSnapshot(c)
    val cap=math.max(PostgresCandidatePolicy.exactScanChunks.toLong,legSize.toLong)+1L
    def small(n: Long): Boolean = n<=PostgresCandidatePolicy.exactScanChunks
    def need(n: Long): Long = math.min(n,legSize.toLong)
    def checkedExact(n: Long): Ranked = {
      val result=exact()
      if(!result.legRows.contains(need(n))) incomplete()
      result
    }
    val known=Option.when(filtered)(count(cap))
    known.filter(small) match {
      case Some(n) => checkedExact(n)
      case None =>
        // Force pgvector to register its GUCs before capturing their values on a newly borrowed connection.
        time.run(exec(c,"SELECT vector_dims('[1]'::vector)"))
        val selected=withSettings(c,firstSettings,time) {
          val first=scan()
          if(known.fold(first.size==legSize)(n => first.size.toLong==need(n))) Right(first)
          else {
            val n=known.getOrElse(count(cap))
            if(first.size.toLong==need(n)) Right(first)
            else if(small(n)) Left(n)
            else {
              val wider=wide(c,time)(scan())
              if(wider.size.toLong!=need(n)) incomplete()
              Right(wider)
            }
          }
        }
        selected match {
          case Left(n) => checkedExact(n)
          case Right(picks) =>
            integrity()
            finish(picks)
        }
    }
  }(())

  private def incomplete(): Nothing = throw RetrievalError.unavailable(UnavailableReason.Incomplete)

  private def wide[A](c: Connection,time: ReadDeadline.Running)(run: => A): A = {
    val saved=time.run(one(c,s"SELECT (extract(epoch FROM current_setting('$StatementTimeout')::interval)*1000)::bigint")(_.getLong(1))).get
    val ceiling=if(saved==0L) WideMillis else WideMillis.min(saved)
    val remaining=time.remainingNanos.fold(ceiling)(ns => ceiling.min((ns-1)/1.millis.toNanos+1))
    time.check()
    // RankingRead further tightens each DECLARE/FETCH to the caller's remaining time.
    try withSettings(c,List(StatementTimeout -> remaining.toString,MaxScanTuples -> WideTuples.toString,
      ScanMemory -> WideMemory.toString),time)(run)
    catch { case e: SQLException if e.getSQLState==QueryCancelled => time.check(); incomplete() }
  }

  private def withSettings[A](c: Connection,settings: List[(String,String)],time: ReadDeadline.Running)(run: => A): A = {
    def set(name: String,value: String): Unit = { exec(c,"SELECT set_config(?,?,true)",name,value); () }
    val saved=time.run(settings.map { (name,_) => name -> one(c,"SELECT current_setting(?)",name)(_.getString(1)).get })
    withSavepoint(c,time) {
      settings.foreach((name,value) => time.run(set(name,value)))
      run
    }(saved.foreach(set))
  }

  /** A failed phase can leave PostgreSQL aborted even if no cursor was opened or a previous one closed cleanly. */
  private def withSavepoint[A](c: Connection,time: ReadDeadline.Running)(run: => A)(restore: => Unit): A = {
    time.check()
    val point=c.setSavepoint()
    def abandon(error: Throwable): Nothing = {
      try c.rollback() catch { case NonFatal(e) =>
        error.addSuppressed(e)
        try c.close() catch { case NonFatal(close) => error.addSuppressed(close) }
      }
      throw error
    }
    def rewind(error: Throwable): Nothing = {
      try { c.rollback(point); c.releaseSavepoint(point) }
      catch { case NonFatal(recovery) => error.addSuppressed(recovery); abandon(error) }
      throw error
    }
    val result=try time.run(run) catch { case NonFatal(error) => rewind(error) }
    // Do not skip cleanup when the call deadline expires. If explicit restoration fails, the unit cannot continue.
    try restore catch { case NonFatal(error) => abandon(error) }
    try c.releaseSavepoint(point) catch { case NonFatal(error) => rewind(error) }
    time.check()
    result
  }
}
