package ponygirls.clickhouse

import scala.concurrent.duration.*

/** The bounds of collection ([[ClickHouseEngine.collect]]; the Chronicle design's section 3).
  *
  * @param horizon how old, by the server's clock, a header's stamp is before a pass may take the header for its
  *   floor: the opening read of the header's unit or, of a void header, the reading of the close's round that sent
  *   it. At least twice a unit's duration. It is there to keep the floor behind the heads of the units that still
  *   read, and is no fence: a read gives rows of the store only where a check of the recorded floor found no floor
  *   above its unit's head ([[ReadView]]). Ten minutes in
  *   production. The store keeps the longest horizon a pass recorded: a pass configured with a shorter one uses the
  *   store's. A pass also holds the horizon it uses to at least twice the stale bound of the `control` its engine
  *   started on, which is the unit duration or, under shorter units, production's 60 s ([[Collector]])
  * @param stagingHorizon how long after a stage's stamp a unit of this engine may open that still records the stage
  *   ([[StageTooOld]]), and what a pass of this engine chooses the candidate for its stage floor by, unless the store
  *   records a longer one, which the pass then uses: its stamp less the staging horizon and less the longer of the
  *   staging horizon and the stale bound of the `control` its engine started on ([[Collector.unnamedBefore]]). At
  *   least twice a unit's duration. An hour in production. Two engines over a store need not agree on it: an engine
  *   whose staging horizon is longer than a pass's is refused a stage below the stage floor that the pass recorded,
  *   in a unit whose head has that floor
  * @param versionsPerDelete the target by which a pass sizes its buckets, and no bound on what one delete judges: a
  *   pass divides the keys of `control`, by a hash of kind and key, into as many buckets as the row versions at or
  *   below the floor need at this many a bucket, one at the least and `buckets` at the most, and sends its deletes
  *   for each. A bucket holds more than the target where the versions are more than `buckets` times the target, and
  *   where its own keys have more versions than the target: every version of a key is in one bucket. The set the
  *   server builds for a delete was measured at about 200 bytes a version (keys of 43 bytes); the target sizes that
  *   set where the keys spread evenly, and bounds neither it nor the server's memory for a delete. The same number
  *   sizes the buckets of a staged table, which are of its stages, from an approximate count of its old stages
  * @param buckets the most buckets of one table in a pass, whatever the store holds
  * @param deleteWait the cutoff of each wait of a pass for a table's unfinished deletes to end, the wait before the
  *   table's first delete and the wait after each delete the pass sends. No bound on the clock: it is read only
  *   after a look at the server's list ([[Collector]]'s `quiet` has what a wait answers at each look). A table has
  *   no bound of its own: it takes as many waits as the pass sends it deletes, and at most one more
  * @param pollPause the pause between two looks at the server's list of unfinished deletes
  * @param floorAttempts how often a pass makes the unit that moves the floor when another writer's commit took its
  *   slot; after that the pass goes on at the floor that is recorded
  */
final case class CollectionLimits(horizon: FiniteDuration, stagingHorizon: FiniteDuration, versionsPerDelete: Long, buckets: Int, deleteWait: FiniteDuration,
  pollPause: FiniteDuration, floorAttempts: Int) {
  def validate(units: UnitLimits): Unit = {
    require(horizon.toMicros % 1000000 == 0 && horizon >= units.duration * 2 && horizon <= CollectionLimits.Longest, "the horizon is at least twice a unit's duration")
    require(stagingHorizon.toMicros % 1000000 == 0 && stagingHorizon >= units.duration * 2 && stagingHorizon <= CollectionLimits.Longest,
      "the staging horizon is at least twice a unit's duration")
    require(versionsPerDelete >= 1, "invalid bound of a delete")
    require(buckets >= 1 && buckets <= 4096, "invalid bucket bound")
    require(deleteWait >= 1.second && deleteWait <= 1.day, "invalid wait for a delete")
    require(pollPause >= 1.milli && pollPause <= 1.minute, "invalid poll pause")
    require(floorAttempts >= 1 && floorAttempts <= 64, "invalid floor attempts")
  }
}
object CollectionLimits {
  private val Longest = 30.days
  /** A horizon of ten minutes, as the Chronicle design proposes (its 3.2, and the owner's "up
    * to a day and ten minutes" of Q-C4); a staging horizon of an hour (3.4). */
  val production: CollectionLimits = CollectionLimits(10.minutes, 1.hour, 1000000L, 64, 10.minutes, 100.millis, 8)
}

/** The floor of a collected store: the engine's own row of `control`, kind `engine.floor`, key `floor`, written by the
  * unit of a collection pass. `slot`: the header the log begins at, or 0, which is no header's, while no pass has
  * taken a header for the floor (a pass over staged tables writes the row all the same); every header below it, every row
  * version at or below it that a newer one at or below it supersedes, and every delete that is alone at or below
  * it, is removed or a pass's to remove. `horizon`, `stagingHorizon`: the longest ones a pass of this store wrote
  * the row with, in milliseconds. `layout`: the layout the engine that wrote the row keeps ([[Floor.Layout]]).
  *
  * `stages`: the stage floor, an instant of the server's clock in milliseconds, 0 while no pass has recorded one. The
  * rows of a stage that was opened before it and that no version in `control` names are a pass's to remove, and no
  * unit whose head has it records such a stage: a unit that records a stage whose age passes reads the stage floor of
  * its own head and refuses a stage opened before it ([[WriteView.record]]). It only rises. It is in `s2`, which a row without one leaves empty. */
private[clickhouse] final case class Floor(slot: Long, horizon: Long, stagingHorizon: Long, layout: String, stages: Long = 0L) {
  def row: Row = Row(Rows.FloorKind, Rows.FloorKey, layout,
    Columns.empty.copy(s1 = stagingHorizon.toString, s2 = if (stages > 0) stages.toString else "", n1 = slot, n2 = horizon))
}
object Floor {
  /** The layout of a store as this engine keeps it.
    *
    * Layout 1 is a store that no pass has collected: it has no floor row, its log begins at its first header, and
    * nothing is ever removed from it. Every engine before collection existed wrote it, and such an engine checked no
    * layout at all. Layout 2 is a collected store: it has the floor row, a writer's check of its chain begins anew
    * at the recorded floor after a break at or below it, stage ids begin with the server's clock, no engine is one
    * that [[check]] refuses for the recorded horizon, and no
    * unit whose head has the recorded stage floor records a stage that was opened before it. The first pass that writes the engine's row
    * makes a store of layout 1 one of layout 2, in that pass's own unit: the first that moves the floor, or the
    * first over a staged table that declares what names its stages, which writes the row for its stage floor also
    * where no floor moves. This engine takes both. A floor row that names another layout is one a later engine
    * wrote under rules this one does not know: this engine refuses the store (`store-layout`) wherever it decides
    * by the row, which is at a start, in a pass, where a writer's chain broke, where a unit records a stage whose
    * age passes, and
    * where a commit decides an empty slot by it ([[ClickHouseFailure.Kind.Layout]]). One reader of the row judges
    * no layout: the check of a read ([[Statements.kept]]) takes `max(n1)` over the row's versions as the floor
    * whatever layout a version names, since a read's statement cannot refuse a store. So a later layout has to
    * keep `n1` of this row as the slot floor with today's meaning, or keep this engine from the store otherwise
    * (a service's own layout row). */
  val Layout = 2

  private[clickhouse] def of(row: Row): Floor =
    Floor(row.columns.n1, row.columns.n2, row.columns.s1.toLongOption.getOrElse(0L), row.body, row.columns.s2.toLongOption.getOrElse(0L))

  /** The most bytes the answer of [[read]] is allowed: twice what the row of an engine of this layout measures at
    * its longest, the names of its five arrays, four numbers of twenty characters in quotes and the layout. The
    * read is the engine's own and has this bound whatever the engine's bound for an answer of data is
    * ([[ClickHouseClient.bounded]]): it is the last statement of every start. */
  private[clickhouse] val AnswerBytes: Long = 2L * ("""{"floors":[],"horizons":[],"stagings":[],"layouts":[],"stages":[]}""".length + 1 + 4 * 22 + Layout.toString.length + 2)

  /** The recorded floor as the store holds it now, whatever any unit's snapshot is: its newest version.
    * @throws ClickHouseFailure `store-layout` for a floor row longer than this layout writes one ([[AnswerBytes]]):
    *   a later engine's, under rules this one does not know, as one that names another layout is ([[check]]);
    *   `store-unavailable` when the server did not answer */
  private[clickhouse] def read(client: ClickHouseClient, within: Option[FiniteDuration] = None): Option[Floor] = {
    def row(record: Record): (Vector[Long], Vector[Long], Vector[String], Vector[String], Vector[String]) =
      (record.wholes("floors"), record.wholes("horizons"), record.texts("stagings"), record.texts("layouts"), record.texts("stages"))
    // `within`: how long the answer is awaited, where that is not a statement's own wait (a commit in doubt).
    within.fold(client.bounded(Collecting.floor, AnswerBytes)(row))(client.bounded(Collecting.floor, AnswerBytes, _)(row)) match {
      case Answer.Done(Vector((Vector(), Vector(), Vector(), Vector(), Vector()))) => None
      case Answer.Done(Vector((Vector(slot), Vector(horizon), Vector(staging), Vector(layout), Vector(stages)))) =>
        Some(Floor(slot, horizon, staging.toLongOption.getOrElse(0L), layout, stages.toLongOption.getOrElse(0L)))
      // One row is the answer, with a floor or without: anything else is none.
      case Answer.Done(_) => throw Statements.unavailable(Answer.Unreadable)
      case Answer.Beyond => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
      case other => throw Statements.unavailable(other)
    }
  }

  /** The most bytes the answer of the engine's row is allowed where a unit reads it at its snapshot
    * ([[Reads.floor]]): twice what the row of an engine of this layout measures at its longest as the read of a key
    * answers it, the names of the eleven columns, the key, five numbers of twenty characters in quotes (the slot of
    * the version, the floor, the two horizons and the stage floor) and the layout. The row of a store whose floor is
    * at slot 1 is about 130 bytes. The read is the engine's own and has this bound whatever the engine's bound for
    * an answer of data is ([[ClickHouseClient.bounded]]). */
  private[clickhouse] val RowBytes: Long =
    2L * ("""{"seq":"","key":"floor","deleted":0,"body":"","s1":"","s2":"","n1":"","n2":"","t1":"0","a1":[],"a2":[]}""".length + 1 + 5 * 20 + Layout.toString.length)

  /** The most bytes the answer of [[held]] is allowed: a slot's commit ids, the floor's numbers and the name of this
    * layout are a few hundred at the most. A longer one holds a floor row that this layout does not write. */
  private[clickhouse] val HeldBytes: Long = 1024

  /** The headers of `slot` and the recorded floor, read by one statement and so in one reading of `control`: the
    * commit ids the slot holds, and of the newest floor row, where there is one, its slot and the layout it names.
    * What a writer decides a slot by that it read empty ([[Writer]]): a floor read by a statement of its own, later,
    * says nothing of the moment at which the slot was read. The floor row is not judged here: one of another layout
    * is evidence of nothing, and is its reader's to refuse. */
  private[clickhouse] def held(client: ClickHouseClient, slot: Long, within: FiniteDuration): Answer[(Vector[String], Option[(Long, String)])] =
    client.bounded(Collecting.held(slot), HeldBytes, within) { record =>
      (record.texts("holders"), Option.when(record.whole("floors") > 0)((record.whole("floor"), record.text("layout"))))
    }

  /** Refuses a store this engine cannot keep the rules of (`store-layout`): one whose floor row names a layout that is
    * not [[Layout]], or one whose recorded horizon is shorter than twice this engine's unit duration. */
  private[clickhouse] def check(floor: Option[Floor], units: UnitLimits): Unit = floor.foreach { recorded =>
    if (recorded.layout != Layout.toString || recorded.horizon < units.duration.toMillis * 2) throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
  }
}

/** The `control` row that authorizes a guarded pass. Its newest version must be live, name the nonempty
  * `holder` in `body` and have an expiry in `n1` (server-clock milliseconds) strictly after the server's clock.
  * A service must never reuse a holder name. These are identifiers, not secrets: the server can record a
  * mutation's condition. */
final case class PassGuard(kind: String, key: String, holder: String)

/** What one collection pass did ([[ClickHouseEngine.collect]]). Its counts are net observations, and no account of
  * what a delete did: the pass counts rows eligible for collection before it sends a delete and again once the
  * server's list shows no unfinished delete of the table. The counts do not test the pass guard. The pass reports
  * the first count less the second where that
  * is above nothing; for a staged table, the sum of its buckets' differences where that is above nothing. Two passes
  * that run at once may both report the same rows. Its floors are those this pass went by, read in its own unit or,
  * where that lost its slot every time, after it ([[Collector.recorded]]): a pass that ran beside this one may have
  * moved either meanwhile.
  *
  * @param head the head the pass read
  * @param floorBefore the recorded floor as the pass's unit read it at its snapshot or, where that unit lost its
  *   slot every time, as the pass read it afterwards, which is then `floorAfter` too; 0 for a store that has none
  * @param floorAfter the recorded floor the pass removed at: `floorBefore` when no header above it had a stamp older
  *   than the horizon, or another writer kept taking the slot of the floor's unit
  * @param horizon the horizon the pass went by: the store's, when it is longer than the configuration's
  * @param floorConflicts how often another writer's commit took the slot of the unit that moves the floor
  * @param superseded row versions that a newer version at or below the floor supersedes, counted as gone
  * @param tombstones deletes that were the only version of their key at or below the floor, counted as gone
  * @param headers headers below the floor, counted as gone
  * @param staged rows of the stages that nothing names, opened before the stage floor, counted as gone, by table
  * @param stageFloor the stage floor the pass removed staged rows below, an instant of the server's clock in
  *   milliseconds: the one its own unit recorded, or the one that was recorded before where the pass collects no
  *   staged table or its unit lost its slot every time; 0 for a store that has none. It is this pass's, and not the
  *   store's when the pass ends: a pass that ran beside it may have recorded a higher one. Every unit whose head has it
  *   refuses to record a stage opened before it ([[StageTooOld]]). One that is ahead of the server's clock refuses
  *   every stage whose stamp is read from that clock meanwhile, and does not say what put it ahead: a pass on a
  *   clock that had stepped forward, or a clock set back since
  * @param ended deletes that the server could not finish and the pass ended; what they had not removed is left for
  *   the next pass. A table whose wait ended so is reported here and not under `unfinished`, also where another
  *   delete of it still ran when the pass stopped waiting
  * @param unfinished tables whose deletes had not ended when the pass stopped waiting, in a wait in which it ended
  *   none; the server goes on with them
  * @param floorTime the time from the pass's turn among this engine's passes, before its first statement is
  *   scheduled, to the beginning of its removal: its question for its privileges, its check of the staged tables it
  *   collects and the floor's unit, with that unit's wait in the writers' queue and every making of it, are in it
  * @param controlTime how long the deletes of `control` took, counts and waits included
  * @param stagedTime the same for the staged tables
  * @param guardLost a guarded pass found its guard gone, including at the first or final look; false for an
  *   unguarded pass. On loss at the first look, the floors are read from the store without a floor unit.
  */
final case class Collected(head: Long, floorBefore: Long, floorAfter: Long, horizon: FiniteDuration, floorConflicts: Int, superseded: Map[String, Long],
  tombstones: Map[String, Long], headers: Long, staged: Map[String, Long], stageFloor: Long, ended: List[Collected.Ended], unfinished: List[String],
  floorTime: FiniteDuration, controlTime: FiniteDuration, stagedTime: FiniteDuration, guardLost: Boolean) {
  /** The sum of the pass's counts, of rows of `control` and of staged tables: net observations, as said above. */
  def removed: Long = superseded.values.sum + tombstones.values.sum + headers + staged.values.sum
  /** One line for a log: counts and names of tables and kinds, no key and no text of the server. */
  def line: String = {
    def byName(counts: Map[String, Long]): String = counts.toList.sortBy(_._1).map((name, count) => s"$name:$count").mkString("[", " ", "]")
    s"head=$head floor=$floorBefore..$floorAfter horizon-ms=${horizon.toMillis} conflicts=$floorConflicts superseded=${byName(superseded)} tombstones=${byName(tombstones)} " +
      s"headers=$headers staged=${byName(staged)} stage-floor=$stageFloor ended=${ended.map(end => s"${end.table}:${end.exception.fold("none")(_.toString)}").mkString("[", " ", "]")} " +
      s"unfinished=${unfinished.mkString("[", " ", "]")} ms=${floorTime.toMillis}+${controlTime.toMillis}+${stagedTime.toMillis}" + (if (guardLost) " guard-lost=true" else "")
  }
}
object Collected {
  /** The name under which a pass reports what it removed where it could not tell the kinds apart: the names of the
    * kinds a delete named were more than a pass reads of them ([[Collecting.KindsAnswer]]), at its count before the
    * delete or at its count after it. What is reported under it is the difference of the two totals, also where
    * the other count was by kind. No kind has this name. */
  val Untold = ""
  /** A delete of `table` that the server could not finish and a pass ended (`KILL MUTATION`). `exception`: the
    * server's exception code for why, when its reason names one (241: memory; 243: no space for the rewrite). */
  final case class Ended(table: String, exception: Option[Int])
}

/** What the checked pass knows about its records on returning to the caller. A commit or caller's effect
  * without a definite answer is not evidence that it left nothing behind.
  */
enum CollectionWrite(val label: String) {
  case Unchanged extends CollectionWrite("unchanged")
  case Written extends CollectionWrite("written")
  case Unknown extends CollectionWrite("unknown")
}
final case class CollectionWrites(floor: CollectionWrite, effect: CollectionWrite) {
  def began: Boolean = floor != CollectionWrite.Unchanged || effect != CollectionWrite.Unchanged
}
final case class CheckedCollection(report: Collected, writes: CollectionWrites)
final case class CollectionInterrupted(writes: CollectionWrites, reason: Throwable) extends RuntimeException(reason)

/** The engine cannot admit collection or establish the access required for a mutation observation. A refusal
  * during a pass's admission records no floor and sends no delete. Settlement, and the waits of an already
  * admitted pass with a before-delete effect, can also refuse a mutation list that is not proven unfiltered.
  *
  * @param missing the grants or visibility the user needs: names of the engine's making, no text of the server
  */
final class CollectionNotPermitted private[clickhouse] (val missing: List[String])
  extends IllegalStateException(s"a collection pass needs privileges this store's user does not hold: ${missing.mkString(", ")}")

/** The statements of a collection pass.
  *
  * Why the deletes are written as they are (observed on 26.10.4.207, slice X1a's experiments). The server evaluates
  * the condition of an `ALTER … DELETE` when it rewrites a part, under its own default profile: no setting of the
  * request reaches it. A default profile that cuts a set short (`max_rows_in_set` with `set_overflow_mode = 'break'`)
  * made the design's first form, "delete what is NOT IN the newest version of each key", delete 99 314 of 200 000
  * live rows. So no delete of the engine names what it keeps:
  *  - each names what goes, by `IN`: a set that is cut short, or a subquery that is, removes less and nothing else;
  *  - the one rule that needs every version of a key to be seen (a delete is alone only if no other version is
  *    there) and the one that needs every name (a stage is unnamed only if no row names it) hold inside their
  *    subquery, and every subquery carries, in a `SETTINGS` clause of its own, the modes that make a limit an error
  *    and the filters that would hide rows ([[Pinned]]): the server keeps the clause with the delete and applies it
  *    where it evaluates the subquery. A limit of the default profile then fails the delete, which the pass ends and
  *    reports, where it would have removed a row that is still read.
  * What no clause reaches is how the server reads the rows of the part it rewrites; the provider's own server has an
  * empty default profile, which its provisioning checks.
  *
  * No data key, body or id of a service enters the text of an unguarded delete. A guarded one also carries its
  * guard's identifiers as parameters. The server keeps the mutation condition in a file, shows it in
  * `system.mutations` and can write it to its log when the delete fails. A delete is bounded by a hash of its keys, never
  * by a range of them.
  */
private[clickhouse] object Collecting {
  val Control = "control"
  val ReadMutations = "SELECT ON system.mutations"
  val ExplainMutations = "CREATE TEMPORARY TABLE ON *.*"
  val ReadInventory = "SELECT ON system.tables"
  val UnfilteredMutations = "unfiltered SELECT ON system.mutations (no applicable row policy)"
  val AccessDenied = 497
  private val Point = List("max_threads" -> "1")
  /** Written into every subquery of a delete: a limit is an error and never a shorter answer, no filter of a profile
    * hides a row, and an aggregate is what the statement says. */
  val Pinned: String = "SETTINGS " + (ClickHouseClient.OverflowModes.map(mode => s"$mode = 'throw'") ++ List("additional_table_filters = {}",
    "additional_result_filter = ''", "aggregate_functions_null_for_empty = 0", "empty_result_for_aggregation_by_empty_set = 0")).mkString(", ")
  /** A delete is sent and not waited for by its own statement: the wait of `mutations_sync` ends at the statement's
    * time bound while the delete goes on (observed: HTTP 408, code 159), so a pass waits by the server's list. The
    * two other settings keep a profile from evaluating a part of the condition where the statement is sent. */
  val Sent: List[(String, String)] = List("mutations_sync" -> "0", "mutations_execute_subqueries_on_initiator" -> "0", "mutations_execute_nondeterministic_on_initiator" -> "0")

  def deletePrivilege(database: String, table: String): String = s"ALTER DELETE ON $database.$table"

  /** What a pass needs of the server's user, each as a grant names it: `ALTER DELETE` on `control` and on each staged
    * table the pass collects (one that declares what names its stages), and the server's list of unfinished
    * deletes. */
  def needed(database: String, tables: List[StagedTable]): List[String] =
    (Control :: tables.filter(_.named.nonEmpty).map(_.name)).distinct.map(deletePrivilege(database, _)) :+ ReadMutations
  def guardedNeeds(database: String, tables: List[StagedTable]): List[String] = {
    val staged = tables.filter(_.named.nonEmpty).map(_.name).distinct
    needed(database, tables) ++ List(ExplainMutations, ReadInventory, s"SELECT ON $database.$Control") ++
      (Control :: staged).map(table => s"SHOW TABLES ON $database.$table") ++
      staged.map(table => s"SELECT(stage) ON $database.$table")
  }

  // Inspect the unoptimized scan in the same query context as the mutation-list read, not a separately
  // privilege-filtered catalog of row policies. Accept only a reader with projection steps above it.
  private val MutationProof = "(SELECT if(count() = 1, any(explain), '') FROM viewExplain('EXPLAIN PLAN', " +
    "'json=1, optimize=0', (SELECT database FROM system.mutations))) AS mutation_plan"
  val MutationScope: Statement = Statement(s"SELECT $MutationProof FORMAT JSONEachRow", Nil, Point, Payload.Alone)
  val MutationPlanAnswerBytes = 8192L
  def unfilteredMutationScan(text: String): Boolean = {
    def unfiltered(plan: io.circe.Json): Boolean = {
      val node = plan.hcursor
      (node.get[String]("Node Type").toOption, node.get[Option[Vector[io.circe.Json]]]("Plans").toOption) match {
        case (Some("Expression"), Some(Some(Vector(child)))) => unfiltered(child)
        case (Some("ReadFromSystemOneBlock"), Some(None | Some(Vector()))) => true
        case _ => false
      }
    }
    io.circe.parser.parse(text).toOption.flatMap(_.asArray).exists {
      case Vector(root) => root.hcursor.downField("Plan").focus.exists(unfiltered)
      case _ => false
    }
  }
  /** Whether the server's user holds all of `privileges`: one row, `result` 1 or 0. The server answers for the
    * user as it is signed in, roles included, and writes nothing. It takes no `FORMAT` clause, so the format of its
    * answer travels as a setting; sent with `readonly` it would answer 0 for every `ALTER`. */
  def granted(privileges: List[String]): Statement = Statement("CHECK GRANT " + privileges.mkString(", "), Nil, List("default_format" -> "JSONEachRow"), Payload.Alone)

  /** One of `of` parts of the keys, by a hash of kind and key (of the stage, for a staged table). */
  final case class Bucket(index: Int, of: Int) {
    def term(hashed: String): String = if (of == 1) "" else s" AND cityHash64($hashed) % {buckets:UInt64} = {bucket:UInt64}"
    def parameters: List[(String, Parameter)] = if (of == 1) Nil else List("buckets" -> Parameter.Whole(of.toLong), "bucket" -> Parameter.Whole(index.toLong))
  }
  object Bucket {
    /** As many buckets as `counted` things would need at `most` to a bucket, one at the least and `limit` at the
      * most: `most` sizes the buckets and bounds none of them. */
    def all(counted: Long, most: Long, limit: Int): Vector[Bucket] = {
      val of = ((counted + most - 1) / most).max(1L).min(limit.toLong).toInt
      Vector.tabulate(of)(Bucket(_, of))
    }
  }

  /** The newest version of the engine's row, whatever the head: one row of arrays, empty for a store without one. */
  val floor: Statement = Statement(
    "SELECT groupArray(n1) AS floors, groupArray(n2) AS horizons, groupArray(s1) AS stagings, groupArray(body) AS layouts, groupArray(s2) AS stages FROM (" +
      s"SELECT n1, n2, s1, body, s2 FROM control WHERE kind = '${Rows.FloorKind}' AND key = '${Rows.FloorKey}' ORDER BY seq DESC LIMIT 1) FORMAT JSONEachRow",
    Nil, Statements.ByParts ++ Point, Payload.Alone)

  /** The headers of a slot and the newest version of the engine's row in one read of `control`, one row whatever is
    * there: the two are of one moment, which two statements are not ([[Floor.held]]). */
  def held(slot: Long): Statement = Statement(
    s"SELECT groupArrayIf(commit_id, kind = '${Rows.HeaderKind}') AS holders, countIf(kind = '${Rows.FloorKind}') AS floors, " +
      s"argMaxIf(n1, seq, kind = '${Rows.FloorKind}') AS floor, argMaxIf(body, seq, kind = '${Rows.FloorKind}') AS layout FROM control " +
      s"WHERE (kind = '${Rows.HeaderKind}' AND key = {key:String}) OR (kind = '${Rows.FloorKind}' AND key = '${Rows.FloorKey}') FORMAT JSONEachRow",
    List("key" -> Parameter.Text(Rows.slotKey(slot))), Statements.ByParts ++ Point, Payload.Alone)

  private def versions(bucket: Bucket): String = s"kind != '${Rows.HeaderKind}' AND seq <= {floor:UInt64}${bucket.term("kind, key")}"
  private def at(floor: Long, bucket: Bucket): List[(String, Parameter)] = ("floor" -> Parameter.Whole(floor)) :: bucket.parameters

  /** The row versions at or below the floor that a newer version at or below the floor supersedes: of each key that
    * has several, all but the newest. Any of them may go at any moment: the state at a head from the floor on is, for
    * each key, its newest version at or below the floor, or a newer one. */
  def superseded(bucket: Bucket): String = s"${versions(bucket)} AND (kind, key, seq) IN (" +
    s"SELECT kind, key, arrayJoin(arrayPopBack(arraySort(groupArray(seq)))) FROM control WHERE ${versions(bucket)} GROUP BY kind, key HAVING count() > 1 $Pinned)"
  /** The deletes that are the only version of their key at or below the floor: without one the key is as absent as
    * with it. A delete whose older versions are still there (the first delete has not reached their part, or was
    * ended) is not alone, and stays: the condition is evaluated against what the table holds then. */
  def lone(bucket: Bucket): String = s"${versions(bucket)} AND deleted = 1 AND (kind, key, seq) IN (" +
    s"SELECT kind, key, max(seq) FROM control WHERE ${versions(bucket)} GROUP BY kind, key HAVING count() = 1 AND argMax(deleted, seq) = 1 $Pinned)"
  /** The headers below the floor, whichever are there: void ones that landed late included. */
  val headers: String = s"kind = '${Rows.HeaderKind}' AND key < {below:String}"

  /** The most bytes of a pass's counts by kind ([[found]]): the names of the kinds a delete names, with a count for
    * each. The answer grows with the kinds a store holds, so it has no bound by its form; it has this one, of its
    * own and not the engine's bound for an answer of data: some thousand kinds of forty bytes. A store whose kinds
    * are more than that is collected all the same: the pass then counts what the delete names as one number
    * ([[total]]), and reports it without the kinds ([[Collected.Untold]]). */
  val KindsAnswer: Long = 65536L

  /** How many row versions at or below the floor there are: what the number of buckets is taken from. */
  def judged(floor: Long): Statement = Statement(s"SELECT count() AS counted FROM control WHERE ${versions(Bucket(0, 1))} FORMAT JSONEachRow", at(floor, Bucket(0, 1)), Statements.ByParts, Payload.Alone)
  /** What a delete of `control` by `condition` would remove, by kind: one row of two arrays. */
  def found(condition: String, parameters: List[(String, Parameter)]): Statement = Statement(
    s"SELECT groupArray(name) AS kinds, groupArray(versions) AS counts FROM (SELECT toString(kind) AS name, count() AS versions FROM control WHERE $condition GROUP BY kind) FORMAT JSONEachRow",
    parameters, Statements.ByParts, Payload.Alone)
  /** What a delete of `control` by `condition` would remove, as one number: one row, whatever the store's kinds. */
  def total(condition: String, parameters: List[(String, Parameter)]): Statement =
    Statement(s"SELECT count() AS counted FROM control WHERE $condition FORMAT JSONEachRow", parameters, Statements.ByParts, Payload.Alone)
  /** The counts of what each delete of `control` names: by kind, and as one number. */
  def foundSuperseded(floor: Long, bucket: Bucket): (Statement, Statement) = (found(superseded(bucket), at(floor, bucket)), total(superseded(bucket), at(floor, bucket)))
  def foundLone(floor: Long, bucket: Bucket): (Statement, Statement) = (found(lone(bucket), at(floor, bucket)), total(lone(bucket), at(floor, bucket)))
  def foundHeaders(floor: Long): (Statement, Statement) = (found(headers, below(floor)), total(headers, below(floor)))
  private def below(floor: Long): List[(String, Parameter)] = List("below" -> Parameter.Text(Rows.slotKey(floor)))

  // Test the newest version before testing its fields. A deleted or expired version must not expose an older lease.
  private val GuardCondition = "(SELECT countIf(notEmpty(body) AND body = {guard_holder:String} AND deleted = 0 " +
    "AND n1 > toUnixTimestamp64Milli(now64(3))) FROM (SELECT body, deleted, n1 FROM control " +
    s"WHERE kind = {guard_kind:String} AND key = {guard_key:String} ORDER BY seq DESC LIMIT 1) $Pinned)"
  private def guardParameters(guard: PassGuard): List[(String, Parameter)] =
    List("guard_kind" -> Parameter.Text(guard.kind), "guard_key" -> Parameter.Text(guard.key), "guard_holder" -> Parameter.Text(guard.holder))
  def guardHeld(guard: PassGuard): Statement =
    Statement(s"SELECT $GuardCondition AS counted FORMAT JSONEachRow", guardParameters(guard), Statements.ByParts, Payload.Alone)
  def guardedDelete(delete: Statement, guard: PassGuard): Statement =
    delete.copy(text = s"${delete.text} AND $GuardCondition", parameters = delete.parameters ++ guardParameters(guard))

  private def delete(table: String, condition: String, parameters: List[(String, Parameter)]): Statement =
    Statement(s"ALTER TABLE $table DELETE WHERE $condition", parameters, Sent, Payload.Alone)
  def deleteSuperseded(floor: Long, bucket: Bucket): Statement = delete(Control, superseded(bucket), at(floor, bucket))
  def deleteLone(floor: Long, bucket: Bucket): Statement = delete(Control, lone(bucket), at(floor, bucket))
  def deleteHeaders(floor: Long): Statement = delete(Control, headers, below(floor))

  /** The stages of a staged table that were opened before `before` ([[Collector.unnamedBefore]]) and carry a clock
    * in their id. */
  private def old(bucket: Bucket): String = s"stage < {before:String} AND position(stage, '-') = ${Stage.ClockDash}${bucket.term("stage")}"
  /** The rows of the old stages of `table` that no version left in `control` names by one of the table's
    * declarations. The names are every version's, whatever its key and its slot. Every version that a snapshot at
    * or above the recorded slot floor can read is in `control` (the newest at or below that floor of its key, unless
    * that is a delete, and everything above it: a pass removes none of them), and a version that may go can be there still, where a delete
    * has not finished: so a stage that no version names is one that no unit which is answered can read by a name of
    * its snapshot, and a stage is not removed while any version names it. (A name in a unit's own writes is no
    * version until the unit's block lands: the unit can read the stage by it, and can find the rows gone.) That it
    * stays unnamed is the stage floor's doing
    * ([[Collector.remove]], with what that rests on): no unit whose head is the slot in which the pass's unit
    * committed, or a later one, records it, and a name is written by the unit that recorded the stage or copied
    * from a row that names it: the rule that adapters keep, which the engine does not check. A stage that a version names is spared by this delete and not for good: a
    * later pass, below its own stage floor, can take its rows once no version left in `control` names it. */
  def unnamed(table: StagedTable, bucket: Bucket): String = {
    val names = table.named.zipWithIndex.map { (name, index) =>
      val stages = s"SELECT arrayJoin(${name.stages}) AS stage FROM control WHERE kind = {named_$index:String}"
      if (bucket.of == 1) stages else s"SELECT stage FROM ($stages) WHERE 1${bucket.term("stage")}"
    }.mkString(" UNION ALL ")
    s"${old(bucket)} AND stage IN (SELECT stage FROM (SELECT stage FROM ${table.name} WHERE ${old(bucket)} GROUP BY stage) WHERE stage NOT IN ($names) $Pinned)"
  }
  private def stages(before: String, bucket: Bucket): List[(String, Parameter)] = ("before" -> Parameter.Text(before)) :: bucket.parameters
  private def named(table: StagedTable): List[(String, Parameter)] = table.named.zipWithIndex.map((name, index) => s"named_$index" -> Parameter.Text(name.kind))
  /** How many old stages a staged table holds, about: what the number of buckets is taken from. */
  def judgedStages(table: StagedTable, before: String): Statement = Statement(
    s"SELECT uniqCombined64(stage) AS counted FROM ${table.name} WHERE ${old(Bucket(0, 1))} FORMAT JSONEachRow", stages(before, Bucket(0, 1)), Statements.ByParts, Payload.Alone)
  def foundUnnamed(table: StagedTable, before: String, bucket: Bucket): Statement = Statement(
    s"SELECT count() AS counted FROM ${table.name} WHERE ${unnamed(table, bucket)} FORMAT JSONEachRow", stages(before, bucket) ++ named(table), Statements.ByParts, Payload.Alone)
  def deleteUnnamed(table: StagedTable, before: String, bucket: Bucket): Statement = delete(table.name, unnamed(table, bucket), stages(before, bucket) ++ named(table))

  /** The deletes of a table that have not ended: how many, how many of them the server could not finish, and the
    * server's exception code in the reason it gives for the oldest of those (0 where it names none, and where none
    * failed). One row of three numbers, whatever the deletes are and however long the server's reasons: a reason is
    * the server's own text, of any length, and the pass needs its code alone. It needs `SELECT ON
    * system.mutations`, which shows a user the deletes of its own tables. */
  def unfinished(table: String, proveVisibility: Boolean): Statement = Statement(
    (if (proveVisibility) s"SELECT $MutationProof, (SELECT count() FROM system.tables WHERE database = currentDatabase() " +
      "AND name = {table:String}) AS visible, " else "SELECT ") + "count() AS unfinished, countIf(latest_fail_reason != '') AS failed, " +
      "toInt64OrZero(extract(argMinIf(latest_fail_reason, create_time, latest_fail_reason != ''), 'Code: (\\\\d+)')) AS code FROM system.mutations " +
      "WHERE database = currentDatabase() AND table = {table:String} AND NOT is_done FORMAT JSONEachRow", List("table" -> Parameter.Text(table)), Point, Payload.Alone)
  /** Ends the deletes of a table that the server could not finish. Its answer is a row for each delete it ended, with
    * the delete's own text: the pass reads none of it ([[Collector]]). */
  def end(table: String): Statement = Statement(
    "KILL MUTATION WHERE database = currentDatabase() AND table = {table:String} AND NOT is_done AND latest_fail_reason != '' FORMAT JSONEachRow",
    List("table" -> Parameter.Text(table)), Nil, Payload.Alone)

  /** A successor observes its entire target set in one list query. It only waits for collection's kind of
    * mutation (ALTER TABLE … DELETE WHERE), not, for example, index maintenance. */
  final class Settlement(tables: List[String]) {
    private val targets = tables.indices.map(i => s"{table_$i:String}").mkString(", ")
    private val parameters = tables.zipWithIndex.map((name, i) => s"table_$i" -> Parameter.Text(name))
    // Both system tables use the request's visibility. A hidden target can make the mutation count look empty.
    private val visible = s"(SELECT groupArray(name) FROM system.tables WHERE database = currentDatabase() AND name IN ($targets))"
    private val hidden = s"arrayFirstIndex(name -> NOT has($visible, name), [$targets]) AS hidden"
    private lazy val absent = s"arrayFilter(i -> NOT has($visible, [$targets][i]), arrayEnumerate([$targets])) AS absent"
    // system.mutations shows the server-formatted command in parentheses.
    private val pending = "database = currentDatabase() AND NOT is_done AND startsWith(command, '(DELETE WHERE ')"
    private val listed = s"FROM system.mutations WHERE $pending AND table IN ($targets) FORMAT JSONEachRow"
    val unfinished: Statement = Statement(
      s"WITH minIf(tuple(indexOf([$targets], table), mutation_id), latest_fail_reason != '') AS failed " +
        s"SELECT $hidden, count() AS pending, failed.1 AS target, failed.2 AS id $listed", parameters, Point, Payload.Alone)
    val confirmation: Statement = Statement(s"SELECT $hidden, count() AS pending $listed", parameters, Point, Payload.Alone)
    lazy val namedUnfinished: Statement = Statement(
      s"WITH minIf(tuple(indexOf([$targets], table), mutation_id), latest_fail_reason != '') AS failed " +
        s"SELECT $MutationProof, $absent, count() AS pending, failed.1 AS target, failed.2 AS id $listed", parameters, Point, Payload.Alone)
    lazy val namedConfirmation: Statement = Statement(s"SELECT $MutationProof, $absent, count() AS pending $listed", parameters, Point, Payload.Alone)
    def end(table: String, id: String): Statement = Statement(
      s"KILL MUTATION WHERE $pending AND table = {table:String} AND mutation_id = {id:String} FORMAT JSONEachRow",
      List("table" -> Parameter.Text(table), "id" -> Parameter.Text(id)), Nil, Payload.Alone)
  }
}

/** What the unit of a pass that moves the floor found and did. */
private[clickhouse] final case class Moved(head: Long, stamp: Long, before: Long, after: Long, horizon: Long, stagingHorizon: Long, stages: Long)

/** The collection pass of one engine (the Chronicle design's 3.3): everything but the unit that moves the floor, which
  * is a unit of the engine's writer. One pass at a time; the engine sees to that. */
private[clickhouse] final class Collector(client: ClickHouseClient, database: String, units: UnitLimits, limits: CollectionLimits,
  pace: Pace, stale: () => Option[Long], clock: ServerClock) {
  /** The floor up to which this engine saw every delete of `control` end: a later pass at the same floor finds
    * nothing there, and does not look. Known to this engine only; another one looks once. */
  private var settled = 0L

  /** The work of the unit that moves the floor: the floor is the newest header whose stamp is longer before this
    * unit's opening read than the horizon, by the server's clock, when that is above the recorded floor. (A header's
    * stamp is its unit's opening read; a void header's is the reading of the close's round that sent it, so the
    * void header of a unit that opened a horizon ago can be too young.) The row is
    * the unit's only write, so a pass that moves nothing, and collects no staged table, takes no slot.
    *
    * `staged`: the pass collects staged tables. Its unit then writes the engine's row whatever it finds, which is a
    * slot wherever that unit commits: the floor and the stage floor ([[Floor.stages]]), each the greater of the recorded
    * one and this pass's own ([[unnamedBefore]]), and the longer of the recorded horizons and its own. So the pass
    * removes the rows of unnamed stages only below a stage floor that a unit of its own committed before the pass
    * looks at a staged row ([[remove]]), also where its own candidates are both older than what is recorded, as a
    * pass of longer horizons has them after one of shorter ones; and the longest horizons a pass ran with are
    * recorded by that pass where its unit commits, for every later pass to choose by. (The row was written only
    * where one of the two
    * floors rose: such a pass removed staged rows without a unit of its own, though it had lost no slot, and its
    * longer staging horizon was never recorded: passes of a shorter one went on choosing the stage floor by their
    * own, and a writer whose staging took longer than that was refused again and again. The second review of the
    * combined tree.) Only a pass whose unit lost its slot every time goes on without one, at what is recorded
    * ([[recorded]]). */
  def move(view: UnitView, staged: Boolean): Moved = {
    val recorded = view.floor
    Floor.check(recorded, units)
    val horizon = recorded.fold(0L)(_.horizon).max(limits.horizon.toMillis)
    covers(horizon)
    val staging = recorded.fold(0L)(_.stagingHorizon).max(limits.stagingHorizon.toMillis)
    val before = recorded.fold(0L)(_.slot)
    val candidate = view.olderThan(view.stamp - horizon)
    val stagesBefore = recorded.fold(0L)(_.stages)
    val stages = if (staged) stagesBefore.max(unnamedBefore(view.stamp, staging)) else stagesBefore
    if (staged || candidate > before) view.moveFloor(Floor(candidate.max(before), horizon, staging, Floor.Layout.toString, stages))
    Moved(view.head, view.stamp, before, candidate.max(before), horizon, staging, stages)
  }

  /** What a pass goes on with when the floor's unit kept losing its slot: the floor that is recorded, and the stage
    * floor that an earlier pass recorded, if one did. */
  def recorded(): Moved = {
    val floor = Floor.read(client)
    Floor.check(floor, units)
    val (head, stamp) = clock.headAndStamp() match {
      case Answer.Done(Vector(read)) => read
      case other => throw Statements.unavailable(other)
    }
    val slot = floor.fold(0L)(_.slot)
    val horizon = floor.fold(0L)(_.horizon).max(limits.horizon.toMillis)
    covers(horizon)
    Moved(head, stamp, slot, slot, horizon, floor.fold(0L)(_.stagingHorizon).max(limits.stagingHorizon.toMillis), floor.fold(0L)(_.stages))
  }

  /** A pass collects only beside a `control` whose stale bound its horizon covers twice (`store-layout` otherwise,
    * before a floor is recorded or anything removed): the bound of the table this engine verified where it started
    * ([[TableCheck.staleBound]]), which is the engine's unit duration, or production's 60 s under an engine of
    * shorter units.
    *
    * What a floor must not overtake, and what each needs of the horizon. The table lets a block land for `bound`
    * after its unit's opening read, whichever engine sent it and whatever that engine's units last.
    *  - A block for a collected slot, a slot below the floor that held a header. It carries the clock of an opening
    *    read that showed the head below its slot: before the slot's header was visible. By the chain the `prev` of
    *    the header that is the floor is the slot's header or a later one, and the stamp that header carries is of
    *    the reading that showed that `prev` as the head (its unit's opening read, or of a void header its close's
    *    round), so of a later reading; and it is the floor only once that stamp is older than the
    *    horizon. So from the pass's stamp on the block is older than the horizon, and the table refuses it
    *    (`not_stale`) if the horizon is at least `bound`. So does the server's check of the head, whatever the
    *    block's stamp: the floor is a header above the slot. The slot's token comes free
    *    once the server has dropped the part that the pass's deletes left empty (the README's "Collection"). The
    *    floor's own slot keeps its header, hence its part and its token. A void header is no different: it carries
    *    the stamp of a read that showed its slot to follow the head. (A slot below the floor that never held a
    *    header is a used-up hole: no pass frees its token.)
    *  - A unit that reads at a head below the floor. The horizon is no fence against that, and is not what keeps
    *    such a unit from a wrong answer: the floor's check of its reads is.
    *
    * A horizon is no fence: beside the second item, the first leaves the time the server takes between judging a
    * block and publishing its part (the README's "What remains believed"). What the rule
    * gives: no engine that the table admits is refused at its start for a horizon (`n2`) that a pass records
    * ([[TableCheck]] takes its unit duration in whole seconds; [[Floor.check]], which
    * [[ClickHouseEngine.createTables]] makes, compares the horizon with twice that duration in whole milliseconds). */
  private def covers(horizon: Long): Unit =
    if (stale().forall(bound => horizon < 2 * bound * 1000)) throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)

  /** A pass's first statement: whether the server's user holds what the pass's deletes need. Asked before the
    * floor's unit, so that a pass which could not remove anything records no floor either; a user that lacks one is
    * then asked for each, so that the refusal names what is missing ([[CollectionNotPermitted]]). */
  def permitted(database: String, tables: List[StagedTable]): Unit = requireGrants(Collecting.needed(database, tables))
  def permittedWithMark(database: String, tables: List[StagedTable]): Unit = {
    requireGrants(Collecting.guardedNeeds(database, tables))
    provingVisibility(Collecting.MutationScope, Statements.OneRowAnswer)(_ => ())
  }

  private def requireGrants(needed: List[String]): Unit = {
    if (!holds(needed)) {
      val missing = needed.filterNot(privilege => holds(List(privilege)))
      // Granted between the two questions: the pass goes on.
      if (missing.nonEmpty) throw new CollectionNotPermitted(missing)
    }
  }

  private def holds(privileges: List[String]): Boolean = one(Collecting.granted(privileges))(_.whole("result")) match {
    case 1L => true
    case 0L => false
    case _ => throw Statements.unavailable(Answer.Unreadable)
  }
  def guardHeld(guard: PassGuard): Boolean = counted(Collecting.guardHeld(guard)) match {
    case 1L => true
    case 0L => false
    case _ => throw Statements.unavailable(Answer.Unreadable)
  }

  private def done[A](answer: Answer[A]): Vector[A] = answer match {
    case Answer.Done(rows) => rows
    case other => throw Statements.unavailable(other)
  }
  /** A read of the pass's own whose answer is one row of numbers, by its form: whether the user may delete, a
    * count, the server's list of unfinished deletes as three numbers. It travels under the bound of that form
    * ([[Statements.OneRowAnswer]]) and not under the engine's bound for an answer of data: an engine that reads
    * its data in small answers still collects. (They were read as data is: through an engine bounded at 40 bytes
    * a pass with something to remove recorded its floor and failed at its first count by kind, before its first
    * delete, at every pass. The second review of the combined tree.) One row is the answer: none, or several, is
    * none. */
  private def one[A](statement: Statement)(decode: Record => A): A = one(statement, Statements.OneRowAnswer)(decode)
  private def one[A](statement: Statement, most: Long)(decode: Record => A): A = single(client.bounded(statement, most)(decode))
  private def single[A](answer: Answer[A]): A = answer match {
    case Answer.Done(Vector(read)) => read
    case Answer.Done(_) | Answer.Beyond => throw Statements.unavailable(Answer.Unreadable)
    case other => throw Statements.unavailable(other)
  }
  private def provingVisibility[A](statement: Statement, most: Long)(decode: Record => A): A = {
    val answer = client.bounded(statement, most + Collecting.MutationPlanAnswerBytes) { row =>
      if (!Collecting.unfilteredMutationScan(row.text("mutation_plan")))
        throw new CollectionNotPermitted(List(Collecting.UnfilteredMutations))
      decode(row)
    }
    answer match {
      case Answer.Failed(_, Some(Collecting.AccessDenied)) =>
        // A privilege admitted initially may have been withdrawn before this very observation.
        val missing = List(Collecting.ReadMutations, Collecting.ExplainMutations, Collecting.ReadInventory)
          .filterNot(grant => holds(List(grant)))
        throw new CollectionNotPermitted(if (missing.nonEmpty) missing else List(Collecting.UnfilteredMutations))
      case other => single(other)
    }
  }
  private def counted(statement: Statement): Long = one(statement)(_.whole("counted"))
  /** What a delete names, by kind (`found._1`): an answer that grows with the store's kinds, under a bound of its
    * own ([[Collecting.KindsAnswer]]). Where the kinds' names are more than that, the pass counts what the delete
    * names as one number (`found._2`) and goes on: nothing of a pass waits on the names of kinds. */
  private def byKind(found: (Statement, Statement)): Map[String, Long] = client.bounded(found._1, Collecting.KindsAnswer) { record =>
    val (kinds, counts) = (record.texts("kinds"), record.wholes("counts"))
    if (kinds.size != counts.size) throw new UnreadableAnswer("counts of several lengths")
    kinds.zip(counts).toMap
  } match {
    case Answer.Done(Vector(byName)) => byName
    case Answer.Beyond => Some(counted(found._2)).filter(_ > 0).map(Collected.Untold -> _).toMap
    case Answer.Done(_) => throw Statements.unavailable(Answer.Unreadable)
    case other => throw Statements.unavailable(other)
  }
  private def sendDelete(table: String, statement: Statement, checked: Boolean): Unit = client.command(statement) match {
    // Only the server's definite answer identifies a missing grant. A lost answer still leaves submission uncertain.
    case Answer.Failed(_, Some(Collecting.AccessDenied)) if checked =>
      throw new CollectionNotPermitted(List(Collecting.deletePrivilege(database, table)))
    case answer => done(answer); ()
  }

  private enum Quiet { case Yes; case Ended(exception: Option[Int]); case Running }
  /** The unfinished deletes of `table`: how many, how many of them failed, and the server's code for the oldest
    * failed one, where its reason names one. */
  private def waiting(table: String, proveVisibility: Boolean): (Long, Long, Option[Int]) = {
    def decode(record: Record) = (record.whole("unfinished"), record.whole("failed"), Some(record.whole("code").toInt).filter(_ > 0))
    val query = Collecting.unfinished(table, proveVisibility)
    if (proveVisibility) provingVisibility(query, Statements.OneRowAnswer) { row =>
      if (row.whole("visible") != 1L) throw new CollectionNotPermitted(List(s"SHOW TABLES ON $database.$table"))
      decode(row)
    } else one(query)(decode)
  }
  /** One wait for the server's list to show no unfinished delete of `table`, this pass's or another's; what it
    * answers is the rule below. A delete that the server could not finish would keep every later delete of the
    * table from ending (observed), and a wait ends the failed ones as that rule says. Each such
    * wait decides at each look at the list, in this order. A failed delete, where this wait has ended none: the
    * failed ones are ended, and the list is looked at again at once. After a delete was ended: `Ended`, at a look
    * that shows no failed delete or that comes [[CollectionLimits.deleteWait]] or more after the wait began. With
    * none ended: `Yes` on an empty list, and `Running`, the delete left to the server, at a look that still shows
    * one that long after the wait began. Otherwise a pause of [[CollectionLimits.pollPause]] and the next look. So
    * the cutoff is read only after a look, and is no bound on the clock. Only `Yes` lets the pass go on with the
    * table ([[Table]]): an empty list after a delete was ended is `Ended`. */
  private def quiet(table: String, proveVisibility: Boolean): Quiet = {
    val start = pace.nanos()
    def waited: Boolean = pace.nanos() - start >= limits.deleteWait.toNanos
    var ended: Option[Option[Int]] = None
    var result: Option[Quiet] = None
    while (result.isEmpty) {
      val (unfinished, failed, code) = waiting(table, proveVisibility)
      if (failed > 0 && ended.isEmpty) {
        endFailed(Collecting.end(table))
        ended = Some(code)
      }
      else if (ended.nonEmpty && (failed == 0 || waited)) result = Some(Quiet.Ended(ended.flatten))
      else if (ended.isEmpty && unfinished == 0) result = Some(Quiet.Yes)
      else if (ended.isEmpty && waited) result = Some(Quiet.Running)
      else pace.pause(limits.pollPause)
    }
    result.get
  }

  private def endFailed(statement: Statement, privilege: Option[String] = None): Unit = {
    // The server's answer contains the killed mutations' text: an answer of any length says that it ran.
    client.bounded(statement, Statements.OneRowAnswer)(_ => ()) match {
      case Answer.Done(_) | Answer.Beyond => ()
      case Answer.Failed(_, Some(Collecting.AccessDenied)) if privilege.nonEmpty =>
        throw new CollectionNotPermitted(privilege.toList)
      case other => throw Statements.unavailable(other)
    }
  }

  def settle(database: String, staged: List[StagedTable]): Boolean = settleTargets(database, staged.map(_.name), allowAbsent = false)

  def settleNamed(database: String, targets: List[String]): Boolean = {
    require(targets.forall(_.matches(Endpoint.Identifier)), "invalid settle target name")
    settleTargets(database, targets, allowAbsent = true)
  }

  private def settleTargets(database: String, names: List[String], allowAbsent: Boolean): Boolean = {
    val tables = (Collecting.Control :: names).distinct.toVector
    def visibility(table: String): String = s"SHOW TABLES ON $database.$table"
    requireGrants(Collecting.ReadMutations :: tables.toList.map(visibility))
    if (allowAbsent) requireGrants(List(Collecting.ExplainMutations, Collecting.ReadInventory))
    val deletes = new Collecting.Settlement(tables.toList)
    def tableAt(index: Long): String =
      if (index >= 1 && index <= tables.size) tables(index.toInt - 1) else throw Statements.unavailable(Answer.Unreadable)
    def checked(row: Record): Long = {
      val hidden = row.whole("hidden")
      if (hidden != 0) throw new CollectionNotPermitted(List(visibility(tableAt(hidden))))
      row.whole("pending")
    }
    // Named looks add at most one JSON integer (including framing) per target.
    val namedAnswerBytes = Statements.OneRowAnswer + 24L * tables.size
    def namedLook[A](statement: Statement)(decode: Record => A): A = {
      val (absent, result) = provingVisibility(statement, namedAnswerBytes)(row => (row.wholes("absent").map(tableAt), decode(row)))
      if (absent.nonEmpty) {
        requireGrants(s"SHOW TABLES ON $database.*" :: absent.toList.map(visibility))
        // Unlike system.tables, EXISTS fails if the caller can't see the target. Recheck each absent name with
        // that access-checked operation: a grant lost during the list read must not look like table absence.
        absent.foreach { table =>
          val exists = Statement(s"EXISTS TABLE $database.$table FORMAT JSONEachRow", Nil, Nil, Payload.Alone)
          client.bounded(exists, Statements.OneRowAnswer)(_.whole("result")) match {
            case Answer.Done(Vector(0L)) => ()
            case Answer.Done(Vector(1L)) | Answer.Failed(_, Some(Collecting.AccessDenied)) =>
              throw new CollectionNotPermitted(List(visibility(table)))
            case other => throw Statements.unavailable(other)
          }
        }
      }
      result
    }
    val start = pace.nanos()
    val ended = scala.collection.mutable.Set.empty[(String, String)]
    var result: Option[Boolean] = None
    while (result.isEmpty) {
      val (unfinished, target, id) = if (allowAbsent)
        namedLook(deletes.namedUnfinished)(row => (row.whole("pending"), row.whole("target"), row.text("id")))
      else one(deletes.unfinished)(row => (checked(row), row.whole("target"), row.text("id")))
      val waited = pace.nanos() - start >= limits.deleteWait.toNanos
      if (unfinished == 0) result = Some(true)
      else if (target != 0) {
        val table = tableAt(target)
        val needed = Option.when(allowAbsent)(s"ALTER DELETE ON $database.$table")
        if (needed.nonEmpty) requireGrants(needed.toList)
        // A successful KILL removes the mutation from the list. Do not send it twice if the server still lists it.
        if (!ended.add((table, id))) throw Statements.unavailable(Answer.Unreadable)
        endFailed(deletes.end(table, id), needed)
        if (waited) {
          val remaining = if (allowAbsent) namedLook(deletes.namedConfirmation)(_.whole("pending"))
          else one(deletes.confirmation)(checked)
          result = Some(remaining == 0)
        }
      }
      else if (waited) result = Some(false)
      else pace.pause(limits.pollPause)
    }
    result.get
  }

  private final class Pass(val guard: Option[PassGuard], beforeFirstDelete: Option[() => Unit]) {
    val proveVisibility: Boolean = beforeFirstDelete.nonEmpty
    private var before = beforeFirstDelete
    private var lost = false
    def guardLost: Boolean = lost
    def look(): Unit = guard.foreach { g => if (!guardHeld(g)) lost = true }
    def submit(table: String, delete: Statement): Boolean = {
      look()
      if (!lost) before.foreach { effect =>
        before = None
        effect()
        look()
      }
      if (lost) false
      else {
        sendDelete(table, guard.fold(delete)(Collecting.guardedDelete(delete, _)), proveVisibility)
        true
      }
    }
  }

  /** The deletes of one table, in order: each is counted by its own condition, sent when the count is not nothing,
    * and waited for before the next. Stops at a wait that answers `Ended` or `Running` ([[quiet]]). */
  private final class Table(name: String, pass: Pass) {
    var ended: Option[Collected.Ended] = None
    var running = false
    /** A delete was sent, the list showed it gone, and rows it names are still there: somebody ended it. */
    var left = false
    def open: Boolean = ended.isEmpty && !running && !pass.guardLost
    private def settle(): Boolean = {
      quiet(name, pass.proveVisibility) match {
        case Quiet.Yes => ()
        case Quiet.Ended(exception) => ended = Some(Collected.Ended(name, exception))
        case Quiet.Running => running = true
      }
      open
    }
    /** Before the first delete: a delete of an earlier pass, or of another one, may still run. */
    def begin(): Boolean = open && settle()
    /** True when the delete was sent and the server's list shows it ended. */
    def remove(delete: Statement): Boolean = open && pass.submit(name, delete) && settle()
  }

  /** Counts by `found`, sends `delete` when there is something, waits, and counts again: what went, by kind. None
    * when the table's deletes were ended or still run, and nothing is known to have gone.
    *
    * The two counts are subtracted name by name only where both are by kind. A count whose kinds' names were
    * beyond the allowance is one number under [[Collected.Untold]] ([[byKind]]), and it has no name in common with
    * a count by kind: where either count is so, what went is the difference of the two totals, reported under
    * [[Collected.Untold]] as well. (Subtracted by name, a first count without its kinds and a second one by kind
    * left the first whole: a delete that another pass ended when it had removed the rows of the long-named kinds
    * was reported to have removed every row it named, those that stayed with them. The reviews of the combined
    * tree's second candidate; `CollectionSuite` has that delete.) Rows that stayed keep the floor from being
    * settled either way ([[Table.left]]). */
  private def removing(table: Table, found: => Map[String, Long], delete: Statement): Option[Map[String, Long]] = {
    val before = found
    if (before.isEmpty) Some(before)
    else if (!table.remove(delete)) None
    else {
      val after = found
      if (after.nonEmpty) table.left = true
      if (before.contains(Collected.Untold) || after.contains(Collected.Untold)) Some(Map(Collected.Untold -> (before.values.sum - after.values.sum)).filter(_._2 > 0))
      else Some(before.map((name, count) => name -> (count - after.getOrElse(name, 0L))).filter(_._2 > 0))
    }
  }

  private def merge(one: Map[String, Long], other: Map[String, Long]): Map[String, Long] = other.foldLeft(one) { case (sum, (name, count)) => sum.updated(name, sum.getOrElse(name, 0L) + count) }

  /** The deletes of `control` at `floor`, sent as [[Table]] sends them: for each bucket the superseded versions and
    * then the deletes left alone; then the headers below the floor. */
  private def control(floor: Long, pass: Pass): (Map[String, Long], Map[String, Long], Long, Table) = {
    val table = new Table(Collecting.Control, pass)
    var (superseded, tombstones, headers) = (Map.empty[String, Long], Map.empty[String, Long], 0L)
    if (floor > settled && table.begin()) {
      Collecting.Bucket.all(counted(Collecting.judged(floor)), limits.versionsPerDelete, limits.buckets).foreach { bucket =>
        if (table.open) removing(table, byKind(Collecting.foundSuperseded(floor, bucket)), Collecting.deleteSuperseded(floor, bucket)).foreach { older =>
          superseded = merge(superseded, older)
          removing(table, byKind(Collecting.foundLone(floor, bucket)), Collecting.deleteLone(floor, bucket)).foreach(alone => tombstones = merge(tombstones, alone))
        }
      }
      if (table.open) removing(table, byKind(Collecting.foundHeaders(floor)), Collecting.deleteHeaders(floor)).foreach(below => headers = below.values.sum)
      // Settled only when every delete was seen to have removed what it named.
      if (table.open && !table.left) settled = floor
    }
    (superseded, tombstones, headers, table)
  }

  /** The rows of the stages of one staged table that nothing names, opened before `before`. */
  private def staged(staged: StagedTable, before: String, pass: Pass): (Long, Table) = {
    val table = new Table(staged.name, pass)
    var rows = 0L
    if (table.begin()) {
      val old = counted(Collecting.judgedStages(staged, before))
      if (old > 0) Collecting.Bucket.all(old, limits.versionsPerDelete, limits.buckets).foreach { bucket =>
        if (table.open) {
          val unnamed = counted(Collecting.foundUnnamed(staged, before, bucket))
          if (unnamed > 0 && table.remove(Collecting.deleteUnnamed(staged, before, bucket))) rows += unnamed - counted(Collecting.foundUnnamed(staged, before, bucket))
        }
      }
    }
    (rows, table)
  }

  /** The candidate for the stage floor of a pass stamped `stamp`: the instant before which a stage that nothing names
    * is taken to be one that nothing ever will name. The stamp less `stagingHorizon` and less the longer of that and
    * the stale bound of the `control` this engine verified ([[TableCheck.staleBound]], as [[covers]] takes it), all
    * in milliseconds: an honest writer records a stage within its staging horizon, and its block lands within the
    * table's bound after that. Twice the staging horizon wherever that is at least the bound. [[move]] passes the
    * longer of the staging horizon that the store records and this engine's own, and records the greater of this
    * candidate and the stage floor recorded before: a longer staging horizon gives an earlier candidate, and lowers
    * no stage floor that is recorded.
    *
    * This choice decides what is useful, never what is safe. Chosen too late, rows that nothing names stay longer.
    * Chosen too early for a writer whose staging horizon is longer than this pass's, that writer is refused a stage
    * it would have recorded ([[StageTooOld]]). A writer that had recorded the stage at
    * a head below the pass's slot, and whose block the server publishes late, is refused nothing where it records:
    * its block finds its slot taken and is dropped while that slot's token is retained, and what its caller is told
    * depends on what resolved the call: `conflict-with-writer` where the block was acknowledged and a read of the
    * slot showed
    * the other header while the caller waited, the class of a constraint's refusal where the server refused the
    * block, or `outcome-unknown`, as where its deadline passed before the unit was resolved.
    * Whether a row can name a stage whose rows a pass removed does not depend on this instant: it is decided by the
    * stage floor's order in the log, on what [[remove]] says that rests on.
    *
    * It is one reading of the clock, and the recorded instant only rises. A stamp that is ahead of true time, by a
    * clock that stepped forward, gives a candidate that far ahead less the offset. Where that is recorded, once the
    * clock is right again, every stage whose opening stamp is read while the clock is behind it is below it, and is
    * refused where
    * a unit whose head has it records it; a stamp that an open unit or a staging call kept from the stepped clock
    * can be at or above it and is not guaranteed to be: `record` checks the age first and then compares the stamp
    * itself with the stage floor of the unit's head, where an equal stamp passes, and passing one says nothing of
    * the other (the README's "The stage floor": how long, and that no pass and no command lowers it today). */
  private[clickhouse] def unnamedBefore(stamp: Long, stagingHorizon: Long): Long = {
    val bound = stale().getOrElse(throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)) * 1000
    stamp - stagingHorizon - stagingHorizon.max(bound)
  }

  def skipped(floorTime: FiniteDuration): Collected = {
    val moved = recorded()
    Collected(moved.head, moved.before, moved.after, moved.horizon.millis, 0, Map.empty, Map.empty, 0L, Map.empty,
      moved.stages, Nil, Nil, floorTime, Duration.Zero, Duration.Zero, guardLost = true)
  }

  /** Everything of a pass after its floor: the deletes of `control` at the recorded floor, then those of the staged
    * tables that declare what names their stages. Nothing here needs another statement of the pass to be right: a
    * pass that ends anywhere, by a failure or by a kill, is gone on with by the next.
    *
    * The staged rows, and why no row names a stage whose rows are removed here. The pass sends the delete of the
    * rows of the stages that were opened before the recorded stage floor `T` (`moved.stages`: the one its own unit recorded, or
    * one an earlier pass did where its unit did not commit) and that no version left in `control` names when the
    * server evaluates the delete, which is after the unit that recorded `T` committed. Two slots are in the
    * argument, and they are two things. `F` is the recorded slot floor at which the `control` leg runs
    * (`moved.after`). It and `T` are of one version of the engine's row: the one that the pass's own unit
    * committed, or the newest that is recorded where that unit did not commit. `C` is the slot in which the unit
    * that wrote that version committed. That unit took its slot floor from its own snapshot, so `F` is at most the
    * head it read, and it committed above that head: `F` is below `C`, and a unit can be open at
    * any head from `F` on, a head between the two as well, and is answered there by the ordinary rules of a read
    * for as long as no floor above its head is recorded when a read of it checks (another pass can record a higher
    * one meanwhile). The premise, in the
    * log's own terms, has two halves: ''every header that is published names as its `prev` the newest header below
    * its own slot, and no slot holds more than one published header''. (The first alone would not do: a second
    * header published into a slot that holds one can name, as the first does, the newest header below that slot.)
    * (A unit's block names the head
    * its unit read and is sent for the slot after it, or, past a slot that
    * it read back empty after an acknowledgment, for the next one with the same `prev` ([[Writer]]): where the
    * premise holds it lands in the first free slot above its `prev`, with used-up holes alone between.) Given that: a block that names a stage
    * and lands above `C` has a `prev` of at least `C`, so its unit recorded no stage opened before `T`: `record`
    * refuses one by its age, or by the stage floor of its head, which is `T` or later ([[WriteView.record]]); a
    * name it copied is of a row of
    * its own snapshot, and the delete sees the copied row or the copy, unless a later pass removed them, which it
    * does only when no snapshot at or above its floor can use them. (Before the copy is published the copied row
    * protects the stage: it is in the state at the copier's head, so a pass removes it only at a slot floor above
    * that head, a slot floor is a header's slot, and the copier's block, where it lands at all, lands before
    * another header above its head is published. Afterwards any name that is left protects it, and the copied row
    * need not be left.) A block that landed below `C` protects the stages it names
    * for as long as its naming version is left in `control`, and no longer: the delete spares every stage that a
    * version left in `control`, of any key and any slot, names by one of the table's declarations, and the pass's
    * `control` leg, which runs before this one and at `F`, not at `C`, can remove a version at or below `F` that a
    * newer one at or below `F` supersedes, whether or not the newer one names the stage; once such a version is gone
    * from `control`, the stage is unnamed where no other version left there names it. Such a version is in no state
    * from `F` on: an earlier name
    * goes only when no snapshot at or above the recorded floor can use it, and a reader below that floor is
    * refused, after a staged read by the floor's statement. A naming version above `F`, and one that is the newest
    * at or below `F` of its key, unless that is a delete (which a pass can remove once it is the only version of
    * its key at or below `F`), stay, also where a newer version above `F` supersedes them, for the snapshots
    * from `F` on that read them; and a version that may go need not be gone when this leg runs: a delete removes its
    * rows part by part, one that the pass ended may have removed some of what it named and not the rest, and one
    * that still runs when the pass stops waiting is left to the server, which goes on with it. A version that is
    * still in `control` when the staged delete is evaluated protects its stage like any other. So the naming
    * versions that are left
    * protect their stages, not every earlier naming block remains, and its stage does not necessarily stay. And a
    * block for slot `C` itself meets the pass's block under the slot's token: by the premise's second half one
    * lands. So no pass deletes the
    * rows of a stage that a snapshot at or above the recorded floor can name, a snapshot between `F` and `C` no
    * more than one above `C`; and nothing promises that a stage stays for good: a later pass with a higher stage
    * floor can take its rows once no version left in `control` names it. The names that protect are those of
    * versions in `control`: a name in the writes of a unit that has not committed protects nothing, and that unit,
    * reading the stage by it, can find the rows gone at a head that no slot floor has passed. It recorded the stage
    * against the stage floor of its own head, below `C`, and its block, whose `prev` is below `C`, is not published
    * once the delete was evaluated, where the premise holds.
    *
    * What the premise rests on, as one proviso: no row names a stage whose rows a pass removed, provided no block
    * is published after the server has forgotten the token of the slot it was sent for. What the engine sends
    * ([[Writer]]'s attempts): the slot after the head, never past a slot in which it finds a header, and the next
    * one, with the same `prev`, only after an acknowledged block whose slot read back empty. While the caller
    * waits that slot is read once more with the recorded floor, and the block goes on only where no floor is
    * above it (a token used up without a block), to no slot where one is (a pass may have emptied it). After the
    * caller was told `outcome-unknown` at its deadline, the block goes on by the empty read-back alone, also past
    * a slot that a pass emptied: what keeps it from being published there is the server and not this engine, by
    * its check of the head (a slot is emptied only below a floor, which is a header above the unit's `prev`).
    * Where the server
    * publishes a block, nothing keeps the premise but the token of the slot the block was sent for, and the
    * server forgets a token in two ways that need different things. When the window has passed it,
    * 100 000 deduplication entries later (the blocks that landed, and the tokens used up without a block, which
    * take places in the window as blocks do): no slot need be collected and no collector's horizon is waited for (a
    * pass over
    * staged tables alone empties no part: a naming block for `C` that the server holds from its constraints on
    * is published beside the pass's header). And when a pass has deleted the slot's part, half a minute after
    * the delete: only this way waits for the collector's horizon, since the slot has to be taken by another unit
    * and a later header to become a pass's floor. No constraint stands in for the token: the
    * server's check of the head and `not_stale` judged the block earlier, when its constraints were evaluated,
    * while its `prev` was the head. In each case the row
    * that the block wrote names a stage whose rows are gone. The conditions and their figures are in the README
    * ("What remains believed"). No pass waits for commits in flight. What the stage floor did remove is the
    * clock's judgement of a stage: the staging horizons of two engines need not agree, and what a pass may
    * take is no cutoff by the time at which a block was judged. */
  def remove(moved: Moved, conflicts: Int, floorTime: FiniteDuration, tables: List[StagedTable], guard: Option[PassGuard],
    beforeFirstDelete: Option[() => Unit]): Collected = {
    val pass = new Pass(guard, beforeFirstDelete)
    val start = pace.nanos()
    val (superseded, tombstones, headers, log) = if (moved.after > 0) control(moved.after, pass) else (Map.empty[String, Long], Map.empty[String, Long], 0L, new Table(Collecting.Control, pass))
    val middle = pace.nanos()
    // Without a recorded stage floor nothing staged is the pass's to remove.
    val before = Stage.before(moved.stages)
    val removed = if (moved.stages > 0) tables.filter(_.named.nonEmpty).map(table => table.name -> staged(table, before, pass)) else Nil
    pass.look()
    val all = log :: removed.map(_._2._2)
    val unfinished = Option.when(log.running)(Collecting.Control).toList ++ removed.collect { case (name, (_, table)) if table.running => name }
    Collected(moved.head, moved.before, moved.after, moved.horizon.millis, conflicts, superseded, tombstones, headers,
      removed.collect { case (name, (rows, _)) if rows > 0 => name -> rows }.toMap, moved.stages, all.flatMap(_.ended), unfinished,
      floorTime, (middle - start).nanos, (pace.nanos() - middle).nanos, pass.guardLost)
  }
}
