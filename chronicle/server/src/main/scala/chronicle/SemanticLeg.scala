package chronicle

import java.sql.Connection
import ponygirls.retrieval.postgres.PostgresCandidatePolicy
import ponygirls.runtime.ServerTimeout

/** Budgets of a semantic (ANN) leg, of the exact ranking that stands in its place or completes it, and of the second
  * pass that completes a short one. The leg's per-tuple filter (authorization, publication, metadata filters) spends
  * the scan budget on every index entry it rejects: rows of other owners or filters, staged, in-flight and not yet
  * vacuumed rows.
  *
  * `exactScanChunks`: the pieces up to which a visible set is ranked exactly, in the place of a walk of the index
  * where the set is counted first, and in the place of the second pass where a walk came back short.
  * `gatePieces`, `gatedScanChunks`: the count that precedes a walk is sent by every request under a filter, so
  * where the pieces that the publications of the filter's sessions recorded under the served embedding space sum
  * to more than `gatePieces` it stops at one above the larger of `gatedScanChunks` and a window
  * ([[SemanticLeg.visibleCap]]), and a set within `gatedScanChunks` is ranked exactly. `completedScanChunks`:
  * the pieces up to which a leg that is still short after its second pass is ranked exactly
  * ([[SemanticLeg.complete]]); a budget in which it is no more than the exact bound completes nothing. */
final case class SemanticLegBudget(firstScanTuples: Int,exactScanChunks: Int,secondScanTuples: Int,secondScanMemoryMultiplier: Int,secondPassMillis: Int,gatePieces: Int,gatedScanChunks: Int,completedScanChunks: Int) {
  Check(firstScanTuples>=1 && exactScanChunks>=0 && secondScanTuples>=firstScanTuples && secondScanMemoryMultiplier>=1 && secondPassMillis>=1 && gatePieces>=0 && gatedScanChunks>=0 && completedScanChunks>=0,
    "config","invalid semantic leg budget")
  // The largest set that this budget ranks exactly keeps a bitmap of its rows exact under the floor of the
  // ranking's working memory ([[SemanticLegBudget.exactSetWorkMemory]]).
  Check(math.max(exactScanChunks,math.max(gatedScanChunks,completedScanChunks))<SemanticLegBudget.exactSetBitmapPages,
    "config",s"a semantic leg budget ranks exactly at most ${SemanticLegBudget.exactSetBitmapPages-1} pieces: the pages that a bitmap holds exactly under ${SemanticLegBudget.exactSetWorkMemory} of work_mem")
}
object SemanticLegBudget {
  /** The pieces up to which a visible set is ranked exactly and not walked (owner decisions Q556 of 2026-12-09,
    * which made it 125,000 pieces, and Q643 of 2026-12-14, which made it 250,000).
    * Chronicle's own: Haystack and Manure name `SemanticScan.Exact`, rank exactly at every size and read no bound. Under a
    * filter a walk needs about 1,000 times the archive's pieces over the filter's to fill a window with an evenly
    * spread text, and the second pass cannot complete what the filter left short.
    *
    * The earlier measurement, which the bound of 125,000 pieces rested on: on production on 2026-12-09, read-only,
    * with the product's statements, on an archive of 6.8 million pieces. Under a project of 99,905 pieces the walk
    * refused two texts of four after 15 to 20 s and answered the others in 1.4 to 3.1 s, where the exact ranking
    * answered every text in 1.8 to 2.4 s; under one of 203,569 pieces the walk answered every text in 0.5 to 1.7 s
    * and the exact ranking took 3.3 to 3.9 s.
    *
    * The measurement that the bound of 250,000 rests on, on the team's deployment on 2026-12-14, read-only, with
    * the product's statements: under projects of 41,836, 65,221, 100,811 and 106,667 pieces, which were ranked
    * exactly at once already, the exact ranking took 0.37 to 1.47 s and the pass through the index 1.3 to 8.3 s,
    * short in 5 of 12 runs; under a project of 217,422 pieces the exact ranking took 2.3 to 3.2 s for each of
    * eight texts and the pass 3.5 to 8.3 s, short for four of the eight; under a project of 311,669 pieces the
    * pass took 0.30 to 3.2 s and was never short, and the exact ranking 3.8 to 5.0 s. So the exact ranking won
    * every run up to 217,422 pieces (20 of 20) and lost every run at 311,669 (8 of 8); it cost 8.8 to 16.2 µs a
    * piece. No size between the two projects was measured: the bound lies between them, and where the two routes
    * cross there is not known.
    *
    * An exact ranking of 250,000 pieces was not measured. By the measured rates it takes 2.2 to 4.1 s (the 8.8 to
    * 16.2 µs a piece of 2026-12-14), 4.0 to 4.8 s (the 16.2 to 19.2 µs of the project of 203,569 pieces on
    * 2026-12-09) or 4.5 to 6.0 s (the 18.0 to 24.0 µs of the project of 99,905 pieces that day). The shortest
    * statement deadline that a search by this bound meets is the 5 s that end a statement of an admitted read of
    * the session search of `search.index: legacy` (`ReadMaterialization.admitted`: the tool calls of an MCP test
    * run; the live MCP endpoint reads without that limit, under the role's statement timeout). Under those 5 s the ranking of a set near the bound is ended at the
    * slower of these rates, and the request fails as a statement's deadline fails it: the margin is small, and it
    * was not measured. Of the route of before, the first pass alone was measured under the project of 217,422
    * pieces: it took 3.5 to 8.3 s and came back short for four of eight texts. Under those 5 s a pass that takes
    * longer is ended and the request fails; a short pass that returns within them is followed by the second pass,
    * which has 5 s of its own, and, where that leaves the leg short or is ended, by the count and the exact ranking
    * that complete it ([[SemanticLeg.counted]]). No time of the second pass or of a completion under that limit was
    * measured, and no outcome of a request. */
  val exactPieces = 250000
  /** The sum, over a filter's sessions, of the pieces that their publications recorded under the served embedding
    * space up to which the count before a walk is taken to [[exactPieces]]: that bound itself, so that the long
    * count is sent where the recorded numbers say that the set can be within the bound, and nowhere else.
    * Measured on production (2026-12-09, the bound at 125,000 pieces and the long count's limit at 125,001): under
    * the two largest projects a count to 125,001 took 0.25 to 0.47 s where the count to 20,001 took 0.03 to 0.05 s,
    * on every request. Measured on the team's deployment (2026-12-14, a diagnostic, one run each): the count of a
    * project's 217,422 pieces, taken whole, took 170 and 200 ms, and of one of 311,669 pieces 251 and 329 ms; the
    * count that stops at 20,001 took 31 to 76 ms under six filters. A count that stops at 250,001 was not
    * measured.
    *
    * The limit was first chosen by the number of
    * the filter's sessions (1,000), which made every count read the whole relation of the admitted sessions (about
    * 200 ms of a count under a project of 663 sessions) and took a filter of many small sessions for a large one.
    * Measured on production (2026-12-10, read-only, one reader, a diagnostic statement that puts this gate, of
    * that day's 125,000 pieces, around the count of before): in the seven projects read the recorded numbers of
    * the served space summed to the
    * visible pieces exactly; the count took 43 ms under a project of 663 sessions where it took 38 to 39 without a
    * gate, 58 to 66 ms under one of 1,281 sessions where it took 20, and 113 to 121 ms under one of 7,113 sessions
    * where it took 23 to 27. The sum itself cost 1.5 ms there: the rest is the relation of the admitted sessions,
    * which the gate reads as far as the sum needs (135 sessions) and the count alone 19 sessions far.
    *
    * An estimate that chooses the count's limit and nothing else: no constraint holds a recorded number equal to
    * the search rows, and a publication of a release before the number was recorded (migration 028) has none and
    * counts as none. The numbers change the limit only where their sum and the rows lie on two sides of
    * `gatePieces`. Where the sum is at most `gatePieces` and the rows are more (the numbers say less), the count
    * runs to the larger limit, where a true sum would have stopped it at the smaller one: to 250,001, where under
    * the bound of 125,000 pieces it stopped at 125,001 for a sum within that bound and at 20,001 for a sum above
    * it. Where the sum is above
    * `gatePieces` and the rows are within it (the numbers say more), the count stops at the smaller limit, and a
    * set above that is walked, and completed where the walk comes back short. Numbers that say less or more than
    * the rows on one side of `gatePieces` choose the limit that the rows would: numbers below the rows and above
    * `gatePieces` still choose the smaller one. The count decides in every case. */
  val gatePieces = exactPieces
  /** The pieces up to which a leg that is still short after its second pass is ranked exactly (owner decision Q556
    * of 2026-12-09): about 10 s at the rate of 16 to 20 µs a piece measured that day (8.1 to 12.0 s at that day's
    * 16.2 to 24.0 µs, 4.4 to 8.1 s at the 8.8 to 16.2 µs of 2026-12-14), a third of the 30 s of a session's
    * statement timeout and of the web's statement deadline. Under an admitted read's 5 s a statement the ranking of
    * more than about 250,000 pieces is ended at 20 µs a piece, and of more than about 310,000 at the slowest rate
    * of 2026-12-14 (311,669 pieces took 3.8 to 5.0 s that day): that is [[exactPieces]] and little more. A
    * completion ranks a set above the bound that its request's count applied: [[exactPieces]], or the 20,000 pieces
    * of `gatedScanChunks` under a filter whose sessions' recorded pieces sum to more than [[gatePieces]], where a
    * search gives [[SemanticLeg.counted]] that bound ([[PieceRetrieval.run]]) and a set of 20,001 to 500,000 pieces
    * that two walks leave short is completed; a larger one is refused after the count that follows them. Whichever
    * bound applied, under those 5 s the completion of a set
    * above about 250,000 pieces is ended at the slower of the measured rates; a completion reaches its 500,000
    * pieces under the longer limits. */
  val completedPieces = 500000
  /** The least `work_mem` under which the exact ranking of a set runs in a space of the form `text`
    * ([[SemanticLeg.underSetMemory]], which [[PieceRetrieval.run]] gives that one statement and takes back after
    * it). That ranking asks for the set's references, and for each owner's vectors, by a key among the values of
    * an array that the statement itself computes ([[StoredVector.Text.ranked]]). PostgreSQL hashes the values of a
    * constant array alone, so wherever a row is tested against such an array again it is compared with the
    * array's elements one by one. Where the planner reads through a bitmap of the key and the bitmap does not fit
    * `work_mem`, the bitmap keeps whole pages, and every row of such a page is tested so: measured on a scratch
    * database (2026-12-15: 200,000 references, 10,000 of them of the set and spread through the table,
    * `work_mem` 64 kB), 5.4 s where the ranking by two lookups a piece took 63 ms, and 51 ms where the bitmap
    * was exact. Under this floor a bitmap of any set that is ranked exactly is exact ([[exactSetBitmapPages]]).
    * 64 MB is what the deployment measured gives the service's role, as [[SearchPolicy.minimumListWorkMemory]]
    * is; a session that has more keeps what it has. A threshold of cost: no answer depends on it. */
  val exactSetWorkMemory = s"${exactSetMegabytes}MB"
  private def exactSetMegabytes = 64
  /** The pages that a bitmap holds exactly under [[exactSetWorkMemory]]: PostgreSQL 18 keeps 64 bytes a page of
    * a bitmap (`tidbitmap.c`: an entry and its share of the table's two pointers), so 64 MB keep 1,048,576.
    * The bound that makes the floor one: a bitmap's pages are at most the rows that it matches; those are at most
    * the set's pieces (a reference a piece, a vector for at most each); and a set is ranked exactly only within
    * one of a budget's three bounds ([[SemanticLegBudget]]: `exactScanChunks`, `gatedScanChunks`,
    * `completedScanChunks`; [[SemanticLeg.counted]] and [[SemanticLeg.complete]] rank no other, and the count that
    * admits a set and its ranking read one snapshot), which a budget holds below this number when it is made.
    * The product's largest is [[completedPieces]]. */
  val exactSetBitmapPages = exactSetMegabytes*1024*1024/64
  /** The first pass is today's scan; a visible set of at most `exactScanChunks` is ranked exactly, before a walk
    * where it is counted first and after a short one otherwise; a larger one by an iterative scan of up to
    * 1,000,000 index entries with 64 times `work_mem` of scan memory (≈ 200 B per entry) for at most 5 s, which
    * completes ≈ 600,000 rejected entries ahead of the visible ones; under a filter whose sessions' recorded
    * pieces sum to more than `gatePieces` the set is ranked exactly before a walk up to the shared exact bound, as
    * it was; a leg that the second pass leaves short is ranked exactly up to `completedScanChunks`. */
  val production: SemanticLegBudget = SemanticLegBudget(PostgresCandidatePolicy.maxScanTuples,exactPieces,1000000,64,5000,gatePieces,PostgresCandidatePolicy.exactScanChunks,completedPieces)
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
  /** The detail of the refusal of an Archive request under a required field whose set was counted first, found
    * within its bound and ranked exactly, in one execution and with no scan of the vector index, where that
    * ranking returned fewer pieces of a term than min(window, the pieces counted): a counted piece was not
    * ranked. The count asks for the pieces of the admitted sessions and the ranking for each one's stored vector
    * too: in a space of the form `text` a piece without a reference, or whose text has no vector, is counted and
    * gives the ranking no row ([[StoredVector.Text.keyed]]). [[incompleteDetail]] would send an operator to a
    * scan that was not made. */
  val unrankedDetail = "semantic candidates incomplete: the pieces under the filter were ranked exactly, with no index scan, and fewer came back than were counted " +
    "(a counted piece has no stored vector to rank it by); retry later or use lexical mode"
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
  /** `run` under at least [[SemanticLegBudget.exactSetWorkMemory]] of `work_mem`, and the transaction's own value
    * again after it: for the one statement that ranks a set exactly in a space of the form `text`
    * ([[PieceRetrieval.run]]), and for nothing else of its transaction. The value is read, raised as
    * [[SearchPolicy.configureLists]] raises the lists' (a session that has more keeps what it has), and after
    * `run` set again to what was read, as the second pass gives its settings back ([[secondPass]]): `work_mem`
    * is also what the memory of a walk of the vector index is a multiple of
    * ([[SearchPolicy.scanMemoryMultiplier]]), and a walk that follows in the transaction must find the session's.
    * Where `run` fails, nothing is given back and its failure is the caller's: no savepoint surrounds this
    * statement (the one leg of [[PieceRetrieval.run]] is never ranked exactly inside the second pass), so a
    * statement that failed has left the transaction aborted, which takes no further statement, and the value is
    * the transaction's, gone with it. Each statement's one row is read to its end: a read under a budget admits
    * nothing while a result of its transaction is open or was left unread.
    *
    * A hybrid statement reads `work_mem` for its word leg ([[PieceRetrieval]]: through both indexes only where
    * the transaction has [[SearchPolicy.minimumListWorkMemory]]). Under this floor it has it, so in a session
    * with less the word leg of the exact ranking reads through both indexes where its other conditions hold,
    * with the memory that this way asks for; the two ways give the same rows. */
  def underSetMemory[A](c: Connection)(run: => A): A = {
    val own=Sql.one(c,"SELECT current_setting('work_mem')")(_.getString(1)).get
    Sql.rows(c,"SELECT set_config('work_mem',greatest(pg_size_bytes(current_setting('work_mem')),pg_size_bytes(?))::text||'B',true)",SemanticLegBudget.exactSetWorkMemory)(_ => ())
    val result=run
    Sql.rows(c,"SELECT set_config('work_mem',?,true)",own)(_ => ())
    result
  }
  /** Where the bounded count of a visible set stops that is read against the exact bound `exact`: enough to tell a
    * set within the bound and a full window. A count that stopped there is above the bound. */
  def visibleCap(exact: Int): Int = math.max(exact,SearchPolicy.candidatesPerLeg)+1
  /** Where the bounded count of a leg's visible set stops that follows a short first pass. */
  def visibleCap(budget: SemanticLegBudget): Int = visibleCap(budget.exactScanChunks)
  private def needed(visible: Long): Long = math.min(SearchPolicy.candidatesPerLeg.toLong,visible)
  private def incomplete: Nothing = throw DomainError("unavailable",incompleteDetail)
  /** `execute(passes)` runs the statement (legs absent from `passes` through the index) and reports each leg's rows by
    * key; `visible(key,cap)` counts a leg's visible set up to `cap`, in the same snapshot. The legs that the first
    * execution left short are counted up to [[visibleCap]] and run again, and completed where they stay short
    * ([[again]]). */
  def complete[K,A](c: Connection,budget: SemanticLegBudget,legs: List[K])(execute: Map[K,LegPass] => A)(rows: A => Map[K,Long])(visible: (K,Int) => Long): A = {
    val first=execute(Map.empty)
    val counted=rows(first)
    val sizes=legs.filter(leg => counted(leg)<SearchPolicy.candidatesPerLeg).map(leg => leg -> visible(leg,visibleCap(budget))).toMap
    val short=sizes.filter((leg,size) => counted(leg)<needed(size))
    if(short.isEmpty) first else again(c,budget,legs,budget.exactScanChunks,sizes,short)(execute)(rows)(visible)
  }
  /** The legs of one visible set that was counted before their first execution: the one leg of a search under a
    * filter (docs/drafts/20261208-0030-chronicle-one-retrieval-spec.md, 4.8), and the legs of the terms of an
    * Archive expression under its required fields, which all rank one set ([[PostgresArchiveIndex]]). `visible`:
    * the set, counted up to [[visibleCap]] of `exact`, the exact bound that the count was taken against: the
    * budget's `exactScanChunks`, or its `gatedScanChunks` where the count's statement found that the pieces which
    * the admitted sessions' publications recorded sum to more than `gatePieces`. The statement says which limit it
    * applied, and the caller gives the bound of that limit: a count that stopped at its limit is above that bound,
    * and is never read as a set within another. `execute(passes)` runs the statement (legs absent from `passes`
    * through the index) and `rows` reports each leg's rows by key, as [[complete]] takes them; `recount(cap)`
    * counts the set again up to `cap`. A set of at most `exact` is ranked exactly, every leg in the one execution,
    * and no index pass is sent. A larger one goes through the index, and the legs that came back short are run
    * again and completed as [[complete]] does ([[again]]), with the set's size known for every leg and read
    * against `exact`: after a count that stopped at the limit above the gate a short leg is therefore not ranked
    * exactly before its second pass, whatever the budget's exact bound. A search under a filter goes on so. The
    * Archive's list does not give such a count here: its legs go on as [[complete]] takes them, which counts a
    * short leg against the budget's exact bound ([[PostgresArchiveIndex]]). A leg that is short in its last
    * execution fails the request: never a silently partial window. `unranked`: the detail of that refusal where
    * the one exact execution of a set within the bound returned fewer rows of a leg than it must, with no index
    * scan sent. Each caller states it: a search under a filter states [[incompleteDetail]], the refusal that it
    * has always given there; the Archive states [[unrankedDetail]]. */
  def counted[K,A](c: Connection,budget: SemanticLegBudget,legs: List[K],visible: Long,exact: Int,unranked: String)(recount: Int => Long)(execute: Map[K,LegPass] => A)(rows: A => Map[K,Long]): A =
    if(visible<=exact) {
      val only=execute(legs.map(_ -> LegPass.Exact).toMap)
      val ranked=rows(only)
      if(legs.exists(leg => ranked(leg)<needed(visible))) throw DomainError("unavailable",unranked)
      only
    } else {
      val first=execute(Map.empty)
      val walked=rows(first)
      val sizes=legs.map(_ -> visible).toMap
      val short=sizes.filter((leg,_) => walked(leg)<needed(visible))
      if(short.isEmpty) first else again(c,budget,legs,exact,sizes,short)(execute)(rows)((_,cap) => recount(cap))
    }
  /** What follows a first execution that left the legs of `short` short, each with the size of its visible set as
    * counted up to [[visibleCap]] of `exact`; `sizes`: every size counted so far.
    *
    * The second execution ranks exactly the short legs whose set is within `exact`, and sends the others through
    * the index under the second pass's budget and deadline. It repeats every leg, and index entries published
    * meanwhile can make a leg that was full come back short (the snapshot freezes rows, not the index traversal):
    * every leg of it is checked.
    *
    * Where the second pass leaves a leg short, or its deadline ends it, the legs that it walked are counted once
    * more, up to [[visibleCap]] of `completedScanChunks`, and where each of those sets is within that bound a third
    * execution ranks them exactly, under the transaction's own statement timeout and scan settings: a filter leaves
    * a walk short however far it goes, and the ranking of such a set is certain and linear in it. Nothing is
    * completed after an exact ranking that was itself short (it reads every counted piece: of the form `text` one
    * has lost its reference), nor where `completedScanChunks` is no more than `exact`: the first count has then
    * shown more pieces than the completion's bound, and no further statement is sent.
    *
    * Every leg of the last execution is checked, and one still short fails the whole request — never a silently
    * partial window. */
  private def again[K,A](c: Connection,budget: SemanticLegBudget,legs: List[K],exact: Int,sizes: Map[K,Long],short: Map[K,Long])(execute: Map[K,LegPass] => A)(rows: A => Map[K,Long])(visible: (K,Int) => Long): A = {
    val passes=short.map((leg,size) => leg -> (if(size<=exact) LegPass.Exact else LegPass.Index))
    val walked=passes.collect { case (leg,LegPass.Index) => leg }.toList
    // The legs of an execution that are short; one that was full until then is counted now.
    def lacking(result: A,known: Map[K,Long]): List[K] = {
      val counted=rows(result)
      legs.filter(leg => counted(leg)<SearchPolicy.candidatesPerLeg && counted(leg)<needed(known.getOrElse(leg,visible(leg,visibleCap(exact)))))
    }
    val second=if(walked.isEmpty) Some(execute(passes)) else secondPass(c,budget)(execute(passes))
    val left=second.map(lacking(_,sizes))
    (second,left) match {
      case (Some(whole),Some(Nil)) => whole
      case _ =>
        // What the second pass left short; where its deadline ended it, every leg that it walked.
        val open=left.getOrElse(walked)
        if(walked.isEmpty || budget.completedScanChunks<=exact || open.exists(leg => passes.get(leg).contains(LegPass.Exact))) incomplete
        val recounted=(walked++open).distinct.map(leg => leg -> visible(leg,visibleCap(budget.completedScanChunks))).toMap
        if(recounted.values.exists(_>budget.completedScanChunks)) incomplete
        val last=execute((passes.keys++open).map(_ -> LegPass.Exact).toMap)
        if(lacking(last,sizes++recounted).nonEmpty) incomplete
        last
    }
  }
  /** The second pass's index scan: larger tuple and memory budgets under its own deadline, in a savepoint so that a
    * cancelled pass leaves the transaction usable; the settings are restored afterwards. None where the pass's
    * deadline ended it: the rollback to the savepoint has given the transaction its own settings back. */
  private def secondPass[A](c: Connection,budget: SemanticLegBudget)(run: => A): Option[A] = {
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
      Some(result)
    } catch {
      case error if PostgresFailures.statementCancelled(error) =>
        c.rollback(savepoint)
        None
    }
  }
}
