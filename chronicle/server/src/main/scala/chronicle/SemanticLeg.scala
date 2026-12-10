package chronicle

import java.sql.Connection
import ponygirls.retrieval.postgres.PostgresCandidatePolicy
import ponygirls.runtime.ServerTimeout

/** Budgets of a semantic (ANN) leg and of the second pass that completes a short one. The leg's per-tuple filter
  * (authorization, publication, metadata filters) spends the scan budget on every index entry it rejects: rows of other
  * owners or filters, staged, in-flight and not yet vacuumed rows. */
final case class SemanticLegBudget(firstScanTuples: Int,exactScanChunks: Int,secondScanTuples: Int,secondScanMemoryMultiplier: Int,secondPassMillis: Int) {
  Check(firstScanTuples>=1 && exactScanChunks>=0 && secondScanTuples>=firstScanTuples && secondScanMemoryMultiplier>=1 && secondPassMillis>=1,"config","invalid semantic leg budget")
}
object SemanticLegBudget {
  /** The first pass is today's scan; a visible set of at most `exactScanChunks` is ranked exactly; a larger one by an
    * iterative scan of up to 1,000,000 index entries with 64 times `work_mem` of scan memory (≈ 200 B per entry) for at
    * most 5 s, which completes ≈ 600,000 rejected entries ahead of the visible ones. */
  val production: SemanticLegBudget = SemanticLegBudget(PostgresCandidatePolicy.maxScanTuples,PostgresCandidatePolicy.exactScanChunks,1000000,64,5000)
}

/** How one execution evaluates a leg: through the HNSW index (the first pass, or the second pass's iterative scan under
  * its larger budget), or by an exact scan of its visible set. */
enum LegPass { case Index, Exact }

/** Detection and completion of short semantic legs. A leg is short when it returns fewer rows than
  * min(candidatesPerLeg, its visible set): rows that exist and pass its filter were not reached. */
private[chronicle] object SemanticLeg {
  val incompleteDetail = "semantic candidates incomplete: the vector index scan ended before it reached the nearest matching chunks " +
    "(index entries being published or not yet vacuumed, or a narrow filter); retry later, narrow the filters or use lexical mode"
  val scopeDeadlineDetail = "semantic candidates incomplete: the pieces of the scope's sessions could not be ranked within the statement deadline; " +
    "name fewer sessions or use lexical mode"
  /** A leg under a scope of sessions: `execute` ranks the scope's pieces exactly, so its window is complete or the
    * read is refused. A statement that the read's deadline ends (the transaction's statement timeout: the ranking is
    * linear in the scope's pieces) is `unavailable` with [[scopeDeadlineDetail]], never a partial window. */
  def scoped[A](execute: => A): A = try execute catch {
    case error if PostgresFailures.statementCancelled(error) => throw DomainError("unavailable",scopeDeadlineDetail)
  }
  def configure(c: Connection,budget: SemanticLegBudget): Unit = {
    SearchPolicy.configure(c)
    Sql.exec(c,s"SET LOCAL hnsw.max_scan_tuples = ${budget.firstScanTuples}")
  }
  /** Where the bounded count of a leg's visible set stops: enough to tell an exact-scan set and a full window. */
  def visibleCap(budget: SemanticLegBudget): Int = math.max(budget.exactScanChunks,SearchPolicy.candidatesPerLeg)+1
  private def needed(visible: Long): Long = math.min(SearchPolicy.candidatesPerLeg.toLong,visible)
  /** `execute(passes)` runs the statement (legs absent from `passes` through the index) and reports each leg's rows by
    * key; `visible(key)` counts a leg's visible set up to `visibleCap`, in the same snapshot. Short legs are run again:
    * exactly when their visible set is small, else through the index under the second pass's budget and deadline.
    * The second execution repeats every leg, and index entries published meanwhile can make a leg that was full come
    * back short (the snapshot freezes rows, not the index traversal): every leg of it is checked, and one still short
    * fails the whole request — never a silently partial window. */
  def complete[K,A](c: Connection,budget: SemanticLegBudget,legs: List[K])(execute: Map[K,LegPass] => A)(rows: A => Map[K,Long])(visible: K => Long): A = {
    val first=execute(Map.empty)
    val counted=rows(first)
    val sizes=legs.filter(leg => counted(leg)<SearchPolicy.candidatesPerLeg).map(leg => leg -> visible(leg)).toMap
    val short=sizes.filter((leg,size) => counted(leg)<needed(size))
    if(short.isEmpty) first else {
      val passes=short.map((leg,size) => leg -> (if(size<=budget.exactScanChunks) LegPass.Exact else LegPass.Index))
      val second=if(passes.values.exists(_==LegPass.Index)) secondPass(c,budget)(execute(passes)) else execute(passes)
      val recounted=rows(second)
      val incomplete=legs.exists(leg => recounted(leg)<SearchPolicy.candidatesPerLeg && recounted(leg)<needed(sizes.getOrElse(leg,visible(leg))))
      if(incomplete) throw DomainError("unavailable",incompleteDetail)
      second
    }
  }
  /** A leg whose visible set was counted before its first execution, `visible` of it up to [[visibleCap]] (a leg
    * under a filter, docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.8): `execute(pass)` runs the
    * statement with the leg in that pass, `rows` reports the leg's rows. It makes no count and decides as
    * [[complete]] decides once it has one. A set of at most `exactScanChunks` is ranked exactly, and no index pass
    * is sent. A larger one goes through the index, and once more under the second pass's budget and deadline
    * where the leg came back short. A leg that is short in its last execution fails the request: never a
    * silently partial window. */
  def counted[A](c: Connection,budget: SemanticLegBudget,visible: Long)(execute: LegPass => A)(rows: A => Long): A = {
    def whole(result: A): Boolean = rows(result)>=needed(visible)
    val last=if(visible<=budget.exactScanChunks) execute(LegPass.Exact) else {
      val first=execute(LegPass.Index)
      if(whole(first)) first else secondPass(c,budget)(execute(LegPass.Index))
    }
    if(!whole(last)) throw DomainError("unavailable",incompleteDetail)
    last
  }
  /** The second pass's index scan: larger tuple and memory budgets under its own deadline, in a savepoint so that a
    * cancelled pass leaves the transaction usable; the settings are restored afterwards. */
  private def secondPass[A](c: Connection,budget: SemanticLegBudget)(run: => A): A = {
    val settings=List("statement_timeout","hnsw.max_scan_tuples","hnsw.scan_mem_multiplier")
    val saved=settings.map(name => name -> Sql.one(c,"SELECT current_setting(?)",name)(_.getString(1)).get)
    val savepoint=c.setSavepoint()
    try {
      Sql.exec(c,ServerTimeout.tightenTransaction(ServerTimeout.Statement),budget.secondPassMillis)
      Sql.exec(c,s"SET LOCAL hnsw.max_scan_tuples = ${budget.secondScanTuples}")
      Sql.exec(c,s"SET LOCAL hnsw.scan_mem_multiplier = ${budget.secondScanMemoryMultiplier}")
      val result=run
      c.releaseSavepoint(savepoint)
      saved.foreach((name,value) => Sql.exec(c,"SELECT set_config(?,?,true)",name,value))
      result
    } catch {
      case error if PostgresFailures.statementCancelled(error) =>
        c.rollback(savepoint)
        throw DomainError("unavailable",incompleteDetail)
    }
  }
}
