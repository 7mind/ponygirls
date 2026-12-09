package ponygirls.clickhouse

/** The two tables of the commit protocol (design 5.1), as statements. `CREATE TABLE IF NOT EXISTS` leaves an existing
  * table as it is: what an existing table is, the engine learns by reading its definition ([[TableCheck]]). */
object ControlTable {
  /** The `not_stale` bound of the design: a block lands only within this many seconds of its unit's opening read. */
  val StaleSeconds = 60
  /** Deduplication entries that the table remembers (design 5.2, "I2 holds for every block that can still arrive"). */
  val DeduplicationWindow = 100000
  /** The most blocks a second that are taken to land in `control`: the ceiling of [[covers]]. A block is one synced
    * `INSERT` into the slot after a head that its writer has read, so writers of the engine land one block for a
    * reading of the head and an `INSERT`, however many units a block holds (several units in one block do not raise
    * it). Observed on 26.10.4.207 for a chain of such writers: 38 to 54 blocks a second with every part synced and
    * 117 to 122 where a sync costs nothing; for senders that read no head, a token each: 237 a second with every
    * part synced (slice X6, `options.md`: the host under load); the design's most for any sender is 250 commits a
    * second. The ceiling is twice the most any sender landed in a table that syncs its parts, and four times the
    * most a chain of the engine's writers landed without syncs. It is no bound on a sender that reads no head on
    * storage where a sync costs nothing: 32 connections landed 1 835 blocks a second in a table without the two
    * `fsync` settings (on which the engine refuses to start). */
  val BlockRateCeiling = 500
  /** What a block is given on the server after the last instant at which `not_stale` lets it pass: twice the
    * engine's bound on a statement in production (20 s), which [[EngineConfig.validate]] holds at or below it. An
    * allowance and no fence: nothing measured holds the server to it between the evaluation of a block's
    * constraints and the addition of its part (design, section 10). */
  val PublicationSeconds = 40
  /** The relation that the engine holds this table's two numbers to (design 5.2, I2): the window is more than the
    * entries it takes during `staleSeconds` and [[PublicationSeconds]], at [[BlockRateCeiling]] a second.
    * Production: 100 000 > 500 x (60 + 40) = 50 000.
    *
    * What the window is needed for, since the server checks the head ([[FollowsHead]]): a block that the server
    * judged while its `prev` was the head, and publishes after the head has moved, is dropped under the token of
    * its slot and by nothing else. That is one of two blocks judged against one head, and an attempt that was
    * judged before the head moved and is held in the server. So a slot's token has to outlive the server's delay
    * between judging a block and publishing it, which is the relation's allowance. What it is no longer needed
    * for: a block that the server judges after the head has moved, however long after the reading whose stamp it
    * carries, is refused by the check, also where the token of its slot has left the window, and whatever the
    * server's clock says. The relation is kept as it was, with the stale bound in it, and so are the limits that
    * follow from it ([[MaxStaleSeconds]]): it asks more of the window than the check leaves to it.
    *
    * What it does not cover, each of which lets a block be published in a slot the head has passed: a server that
    * holds one `INSERT` between its constraints and its part for longer than the allowance while others commit; a
    * sender faster than the ceiling; and tokens that were used up without a block, which take their places in the
    * window as blocks do. */
  def covers(staleSeconds: Long, window: Long): Boolean = window > BlockRateCeiling.toLong * (staleSeconds + PublicationSeconds)
  /** The longest bound [[covers]] admits beside production's window: 159 s. */
  val MaxStaleSeconds: Int = (DeduplicationWindow - 1) / BlockRateCeiling - PublicationSeconds
  val Registered = "registered"
  /** The server's own check of the head (owner decision Q317): a header is taken only while its `prev` is the head,
    * the newest header that `control` holds when the server judges the block ([[followsHead]]). A block that is
    * judged after the head has moved is refused, whatever the server's clock says and whether or not the server
    * still retains the token of the block's slot; one that was judged while its `prev` was the head and is
    * published afterwards is not ([[covers]]). The README's "The server's check of the head" has what it reads and
    * when, and what the engine does with its refusal.
    *
    * Its place, after `registered` and before the two bounds against the clock: a block that several constraints
    * refuse is answered by the first of them, so a writer that the server does not know is told that, and a block
    * that is told `not_stale` or `lease` was judged while its `prev` was the head. */
  val FollowsHead = "follows_head"
  val NotStale = "not_stale"
  val Lease = "lease"

  /** Lost when the server restarts: a writer registers again, under a fresh id, before it reads the head. */
  val incarnation: String =
    "CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0"

  /** Every version of every transactional row and one header per unit of work: the only commit point. Not partitioned
    * (one block must be one part) and narrow (design 2.7). The server refuses a block whose writer it does not know,
    * whose header names a `prev` that is not the head ([[FollowsHead]]), whose opening read is older than
    * `staleSeconds`, or whose lease has ended. */
  def control(database: String, staleSeconds: Int): String = control(database, staleSeconds, DeduplicationWindow)

  /** The same with a deduplication window of `window` entries. Production's is [[DeduplicationWindow]] and nothing a
    * service can reach makes a table with another: this statement is the package's own, for the suites that need a
    * token to leave the window after a few blocks ([[ClickHouseEngine.over]]).
    *
    * A table of production's window is made only with a bound that the window covers ([[covers]]): a bound and a
    * window that break the relation cannot be configured. A window of the suites is outside the relation by its
    * purpose, which is to break it. */
  private[clickhouse] def control(database: String, staleSeconds: Int, window: Int): String = {
    require(database.matches(Endpoint.Identifier), "invalid database name")
    require(staleSeconds >= 1 && staleSeconds <= MaxStaleSeconds, "invalid stale bound")
    require(window >= 1, "invalid deduplication window")
    require(window != DeduplicationWindow || covers(staleSeconds, window), "the deduplication window does not cover the stale bound")
    s"""CREATE TABLE IF NOT EXISTS control(
       |  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
       |  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
       |  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
       |  CONSTRAINT $Registered CHECK joinGet('$database.incarnation', 'ok', writer) = 1,
       |  CONSTRAINT $FollowsHead CHECK ${followsHead(database)},
       |  CONSTRAINT $NotStale CHECK issued_at >= now64(3) - INTERVAL $staleSeconds SECOND,
       |  CONSTRAINT $Lease CHECK valid_until >= now64(3))
       |ENGINE = MergeTree ORDER BY (kind, key, seq)
       |SETTINGS non_replicated_deduplication_window = $window, fsync_after_insert = 1, fsync_part_directory = 1,
       |         enable_block_number_column = 1, enable_block_offset_column = 1""".stripMargin
  }

  /** The condition of [[FollowsHead]]: of a header, that its `prev` is the newest header of `database`'s `control`,
    * read by the end of the headers' keys as the opening read of a unit reads it ([[Statements.headAndStamp]]), and
    * 0 where the table holds none. */
  private[clickhouse] def followsHead(database: String): String =
    s"kind != '${Rows.HeaderKind}' OR prev IN (SELECT max(seq) FROM (SELECT seq FROM $database.control WHERE kind = '${Rows.HeaderKind}' ORDER BY key DESC LIMIT 1))"

  /** `incarnation` as the server holds the table that [[incarnation]] makes in `database`: its definition in
    * `system.tables`, every identifier quoted ([[TableCheck]]; observed on 26.10.4.207). */
  private[clickhouse] def incarnationHeld(database: String): String =
    s"CREATE TABLE `$database`.`incarnation` (`session` String, `ok` UInt8) ENGINE = Join(`ANY`, `LEFT`, `session`) SETTINGS persistent = 0"

  /** `control` as the server holds the table that [[control]] makes, but for the granularity of the index, which the
    * server adds from its own default. */
  private[clickhouse] def controlHeld(database: String, staleSeconds: Int, window: Int): String =
    s"CREATE TABLE `$database`.`control` (`seq` UInt64, `kind` LowCardinality(String), `key` String, `deleted` UInt8, `body` String, " +
      "`s1` String, `s2` String, `n1` Int64, `n2` Int64, `t1` DateTime64(6), `a1` Array(String), `a2` Array(String), " +
      "`commit_id` String, `prev` UInt64, `void` UInt8, `writer` String, `issued_at` DateTime64(3), `valid_until` DateTime64(3), " +
      s"CONSTRAINT $Registered CHECK joinGet('$database.incarnation', 'ok', `writer`) = 1, " +
      s"CONSTRAINT $FollowsHead CHECK (`kind` != '${Rows.HeaderKind}') OR (`prev` IN (SELECT max(`seq`) FROM (SELECT `seq` FROM `$database`.`control` WHERE `kind` = '${Rows.HeaderKind}' ORDER BY `key` DESC LIMIT 1))), " +
      s"CONSTRAINT $NotStale CHECK `issued_at` >= (now64(3) - toIntervalSecond($staleSeconds)), " +
      s"CONSTRAINT $Lease CHECK `valid_until` >= now64(3)) " +
      "ENGINE = MergeTree ORDER BY (`kind`, `key`, `seq`) " +
      s"SETTINGS non_replicated_deduplication_window = $window, fsync_after_insert = 1, fsync_part_directory = 1, " +
      "enable_block_number_column = 1, enable_block_offset_column = 1"
}

/** A column of a staged table besides the four every staged table has. */
enum StagedColumn(val name: String) {
  /** `String`: any text, kept as written. */
  case Text(column: String) extends StagedColumn(column)
  case Texts(column: String, bloom: Boolean) extends StagedColumn(column)
  case Wholes(column: String) extends StagedColumn(column)
  /** `String` with ClickHouse's text index over its lower-cased tokens (design 2.5). */
  case SearchableText(column: String) extends StagedColumn(column)
  /** `Array(Float32)` of exactly `dimension` elements, which the table checks. No vector index (design 2.6). */
  case Vector(column: String, dimension: Int) extends StagedColumn(column)
}

/** Which rows of `control` name the stages of a staged table (the Chronicle design's 3.4): the rows of `kind`, each
  * of which names the stage ids that `stages` yields. `stages` is an expression of the server over the row's columns
  * (`key`, `body`, `s1`, `s2`, `n1`, `n2`, `t1`, `a1`, `a2`) of type `Array(String)`; an empty text in it names
  * nothing. It is the adapter's own text, a constant of its code: it is written into a statement as it is, and no
  * value of a row or of a caller belongs in it.
  *
  * What the declaration is for. A collection pass ([[ClickHouseEngine.collect]]) may remove the rows of the stages of a
  * table that no version left in `control` names by one of the table's declarations. So a declaration must yield
  * every stage id that a row of its kind holds for this table, wherever the row holds it (a typed column, an array, a
  * field of its body): a stage that is named where no declaration looks is taken for one that nothing names, and its
  * rows are a pass's to remove once the stage is below a recorded stage floor. Naming too much costs nothing: a stage id is used for one staging step, in
  * one table, so a kind that names stages of two tables is declared for both. */
final case class StageNames(kind: String, stages: String) {
  Rows.requireName(kind)
  Rows.requireText(stages)
  require(stages.trim.nonEmpty && !stages.contains(';'), "invalid stage expression")
}
object StageNames {
  /** The stage a row keeps in `s1`. */
  def s1(kind: String): StageNames = StageNames(kind, "[s1]")
  /** The stage a row keeps in `s2`. */
  def s2(kind: String): StageNames = StageNames(kind, "[s2]")
  /** The stages a row keeps in `a1`. */
  def a1(kind: String): StageNames = StageNames(kind, "a1")
  /** The stages a row keeps in `a2`. */
  def a2(kind: String): StageNames = StageNames(kind, "a2")
  /** The stage a row keeps as the text of the field `field` of its body, a JSON object. */
  def bodyField(kind: String, field: String): StageNames = {
    require(field.matches(Endpoint.Identifier), "invalid body field")
    StageNames(kind, s"[JSONExtractString(body, '$field')]")
  }
}

/** A staged table (design 5.1, 5.7): append-only rows `(namespace, source, stage, ordinal, …)`, ordered so that the
  * filter every read puts on it, `(source, stage)`, is a filter on its primary key. A row is visible only through a
  * `control` row that names its stage. The deduplication window drops a statement delivered twice under its token and
  * nothing else depends on it.
  *
  * It is as durable as `control`: every part is synced (`fsync_after_insert`, `fsync_part_directory`), so that a
  * `control` row that survives a power loss does not name staged rows that did not. The design's section 5.1 had
  * given staged tables the window only; this is its correction (its "Corrections from the implementation"). The cost
  * is that of the same settings on `control`: 4 to 13 ms per staged `INSERT` here (the design's experiment 19).
  *
  * `named`: which rows of `control` name its stages ([[StageNames]]). A collection pass removes rows of this table
  * only by these declarations; of a table without one it removes nothing, ever. The declarations are no part of the
  * table the server holds: [[create]] is the same statement with and without them.
  */
final case class StagedTable(name: String, columns: List[StagedColumn], named: List[StageNames] = Nil) {
  require(name.matches(Endpoint.Identifier) && !StagedTable.Reserved.contains(name), "invalid staged table name")
  require(columns.nonEmpty && columns.forall(_.name.matches(Endpoint.Identifier)), "invalid staged column name")
  require((StagedTable.Fixed ++ columns.map(_.name)).distinct.size == StagedTable.Fixed.size + columns.size, "duplicate staged column")
  require(columns.count { case _: StagedColumn.Vector => true; case _ => false } <= 1, "one vector column per staged table")
  columns.foreach { case StagedColumn.Vector(_, dimension) => require(dimension >= 1 && dimension <= 65536, "invalid dimension"); case _ => () }
  require(named.size <= StagedTable.MaxNames, s"more than ${StagedTable.MaxNames} declarations of what names a table's stages")

  def create: String = {
    val declared = columns.map {
      case StagedColumn.Text(column) => s"$column String"
      case StagedColumn.Texts(column, _) => s"$column Array(String)"
      case StagedColumn.Wholes(column) => s"$column Array(UInt64)"
      case StagedColumn.SearchableText(column) => s"$column String"
      case StagedColumn.Vector(column, _) => s"$column Array(Float32)"
    }
    val indexes = columns.collect { case StagedColumn.SearchableText(column) =>
      s"INDEX ${column}_text $column TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower($column))"
      case StagedColumn.Texts(column, true) => s"INDEX ${column}_bloom $column TYPE bloom_filter GRANULARITY 1"
    }
    val constraints = columns.collect { case StagedColumn.Vector(column, dimension) => s"CONSTRAINT dimension CHECK length($column) = $dimension" }
    val body = ("namespace String, source String, stage String, ordinal UInt32" :: declared ++ indexes ++ constraints).mkString(", ")
    s"CREATE TABLE IF NOT EXISTS $name($body) ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) " +
      s"SETTINGS non_replicated_deduplication_window = ${StagedTable.DeduplicationWindow}, fsync_after_insert = 1, fsync_part_directory = 1"
  }

  /** The table as the server holds what [[create]] makes in `database`: its definition in `system.tables`, every
    * identifier quoted, but for the granularity of the index, which the server adds from its own default
    * ([[TableCheck]]; observed on 26.10.4.207, which gives a text index a granularity of its own). */
  private[clickhouse] def held(database: String): String = {
    val declared = columns.map {
      case StagedColumn.Text(column) => s"`$column` String"
      case StagedColumn.Texts(column, _) => s"`$column` Array(String)"
      case StagedColumn.Wholes(column) => s"`$column` Array(UInt64)"
      case StagedColumn.SearchableText(column) => s"`$column` String"
      case StagedColumn.Vector(column, _) => s"`$column` Array(Float32)"
    }
    val indexes = columns.collect { case StagedColumn.SearchableText(column) =>
      s"INDEX `${column}_text` `$column` TYPE text(`tokenizer` = `splitByNonAlpha`, `preprocessor` = lower(`$column`)) GRANULARITY 100000000"
      case StagedColumn.Texts(column, true) => s"INDEX `${column}_bloom` `$column` TYPE bloom_filter GRANULARITY 1"
    }
    val constraints = columns.collect { case StagedColumn.Vector(column, dimension) => s"CONSTRAINT dimension CHECK length(`$column`) = $dimension" }
    val body = ("`namespace` String, `source` String, `stage` String, `ordinal` UInt32" :: declared ++ indexes ++ constraints).mkString(", ")
    s"CREATE TABLE `$database`.`$name` ($body) ENGINE = MergeTree ORDER BY (`namespace`, `source`, `stage`, `ordinal`) " +
      s"SETTINGS non_replicated_deduplication_window = ${StagedTable.DeduplicationWindow}, fsync_after_insert = 1, fsync_part_directory = 1"
  }
}
object StagedTable {
  val DeduplicationWindow = 10000
  /** Each declaration is a parameter and a branch of one statement of a pass. */
  val MaxNames = 32
  private val Fixed = List("namespace", "source", "stage", "ordinal")
  private val Reserved = Set("control", "incarnation")
}

/** What an engine verifies of its tables before it uses them (the independent review's finding 4): that `control`,
  * `incarnation` and every staged table declared to it are the tables its own statements make. `CREATE TABLE IF NOT
  * EXISTS` says nothing of a table that exists, and the protocol rests on what a table is: `control` with a
  * deduplication window of 0 lets two writers at one head both land; partitioned, it writes one unit as several
  * parts; a staged table without the two `fsync` settings loses acknowledged rows that a durable row names.
  *
  * What is compared. The server's own text of a table's definition (`create_table_query` of `system.tables`, read
  * with every identifier quoted, so that the text does not depend on which names the server takes for keywords) with
  * the text it holds of a table that the engine's statement made ([[ControlTable.controlHeld]],
  * [[ControlTable.incarnationHeld]], [[StagedTable.held]]). The text before its `SETTINGS` as it is: the engine and
  * its arguments, the sorting key, the columns with their types in their order, the constraints, the indexes; and so
  * that there is nothing else, no partition key, no sampling key, no primary key of its own, no `TTL`, no projection,
  * no default and no codec of a column. The settings by name and value, in whatever order the server keeps them (it
  * appends a setting that an `ALTER` added, so a table that an administrator brought to the engine's settings holds
  * them in another order than the engine's statement): every setting of the engine's statement with its value, and
  * no other, but for the granularity of the index, which the server adds from its own default and nothing here
  * relies on.
  *
  * The bound of `not_stale` is the engine's unit duration; or production's ([[ControlTable.StaleSeconds]]) under an
  * engine of shorter units, which then ends its own units before the table would (the suites run such an engine
  * beside production's table). No engine starts on a longer bound than it is configured for, or than production's:
  * the bound is one of the two numbers of [[ControlTable.covers]], and the window, which is the other, is the
  * engine's own exactly.
  *
  * A table that differs is `store-layout` ([[ClickHouseFailure.Kind.Layout]]), and so is one that is not there after
  * its own statement was acknowledged. Before a unit of an engine whose `createTables` was not called, a table that
  * is not there is no layout: nothing was made, another process's start may yet make it, and the unit fails as it
  * did, `store-unavailable` with the server's code for a table it does not know, from the read of the definitions:
  * none of its own statements is sent, so that a table made meanwhile is verified before it is used. The
  * texts are those of 26.10.4.207: a server that writes a definition otherwise is refused as well, at every start,
  * which is the cautious side of not knowing its tables.
  *
  * The user of a service reads this of its own tables without a grant beyond `SELECT` on its database (`system.tables`
  * shows a user the tables it may read; observed as the provider's restricted user, `nix/clickhouse/README.md`).
  *
  * A table is known to an engine once [[verify]] has found it to be the engine's; afterwards [[verify]] sends
  * nothing for it. Nothing is held while a definition is read: a unit never waits for another
  * caller's read, and two callers that meet a table unverified at once may each read it. A table that somebody
  * alters under a running engine is met by the next start.
  *
  * How long the read's answer may be. The definitions are the engine's own to read, whatever its bound for an
  * answer of data is ([[EngineConfig.maxAnswerBytes]]): they travel with a bound of their own
  * ([[ClickHouseClient.bounded]]), taken from what the engine expects of the tables it asks for, twice the text it
  * holds of each ([[TableCheck.allowance]]). A definition that the engine accepts differs from that text in the
  * order of its settings, in the granularity of the index and, for `control`, in the digits of its bound, and is
  * never twice as long: so an answer beyond the allowance holds a table that is not the engine's, and is refused as
  * that, `store-layout`, and not as a server that did not answer. The tables go into statements by the bytes of
  * their allowances, [[TableCheck.AnswerBudget]] a statement at the most, and a table that needs more by itself
  * travels alone. (They used to go by their number, 256 a statement, through the bound for an answer of data: the
  * engine's two tables are 1 042 bytes, so that under a bound of 512, which served small reads before the tables
  * were verified, every start failed `store-unavailable`: the second review of the combined slice.)
  *
  * @param stale the engine's unit duration in seconds
  * @param window the deduplication window `control` must have
  * @param budget the most a statement's answer is allowed, but for a table that needs more by itself
  */
private[clickhouse] final class TableCheck(client: ClickHouseClient, database: String, stale: Long, window: Int, budget: Long = TableCheck.AnswerBudget) {
  /** The definitions this engine found as it makes them. */
  private val verified = java.util.concurrent.ConcurrentHashMap.newKeySet[String]()
  private val Stale = "toIntervalSecond\\(([0-9]{1,4})\\)".r

  /** The `not_stale` bound of the `control` this engine verified, in seconds; None until it has verified one. */
  @volatile private var bound: Option[Long] = None
  /** The bound of the table this engine starts on: its own unit duration, or production's under shorter units. What
    * a collection pass holds its horizon against ([[Collector]]): a block of that table can land for so long after
    * its unit's opening read. */
  def staleBound: Option[Long] = bound

  private def control(held: String): Boolean = Stale.findAllMatchIn(held).map(_.group(1).toInt).toList match {
    case List(found) =>
      val same = (found == stale || (found == ControlTable.StaleSeconds && stale < ControlTable.StaleSeconds)) &&
        TableCheck.same(held, ControlTable.controlHeld(database, found, window))
      if (same) bound = Some(found.toLong)
      same
    case _ => false
  }

  /** The engine's two tables and `staged`, those of them this engine has not verified yet, by one statement; nothing
    * is sent when there is none.
    * @param made the tables' own statements were acknowledged just before (`createTables`): one that is not there
    *   is then refused. Otherwise (before a unit, and before a
    *   pass's deletes) a table that is not there is no layout, and what asked does not run either,
    *   and the table is looked for again the next time. (The unit
    *   used to go on to its own statements: a `control` made between this read and the unit's opening, by anything,
    *   was then written to without ever having been verified; `TablesSuite` makes one without deduplication there.)
    * @throws ClickHouseFailure `store-layout` when one of them is not what the engine creates; `store-unavailable`
    *   when the server did not answer */
  def verify(staged: List[StagedTable], made: Boolean): Unit = {
    val expected: List[TableCheck.Expected] =
      TableCheck.Expected("control", s"control/$stale/$window", control(_), ControlTable.controlHeld(database, stale.toInt.max(ControlTable.StaleSeconds), window)) ::
        TableCheck.Expected("incarnation", "incarnation", TableCheck.same(_, ControlTable.incarnationHeld(database)), ControlTable.incarnationHeld(database)) ::
        staged.map(table => TableCheck.Expected(table.name, table.held(database), TableCheck.same(_, table.held(database)), table.held(database)))
    val pending = expected.filterNot(table => verified.contains(table.known))
    TableCheck.statements(pending, budget).foreach { group =>
      val held = client.bounded(TableCheck.definitions(group.map(_.name).distinct), TableCheck.allowance(group)) { row =>
        val (names, definitions) = (row.texts("names"), row.texts("definitions"))
        if (names.size != definitions.size || names.distinct.size != names.size) throw new UnreadableAnswer("the tables' definitions do not match their names")
        names.zip(definitions).toMap
      } match {
        // One row is the answer, whatever tables are there.
        case Answer.Done(Vector(held)) => held
        // The server's answer, longer than the definitions the engine makes of these tables can be together: one of
        // them is another table.
        case Answer.Beyond => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
        case other => throw Statements.unavailable(other)
      }
      var missing = false
      group.foreach { case TableCheck.Expected(name, known, same, _) =>
        held.get(name) match {
          case Some(definition) if same(definition) => verified.add(known)
          case None if !made => missing = true
          case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
        }
      }
      // After every table that is there was judged: a table of another layout is told as that, whatever else is missing.
      if (missing) throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(TableCheck.UnknownTable))
    }
  }

  /** Whether the table named `incarnation` is the engine's own, for the one state in which nothing else says so
    * before a table is made beside it: `incarnation` there and `control` not ([[ClickHouseEngine.laidOut]]). The
    * comparison is the one [[verify]] makes of that table, asked for it alone by one statement. Nothing is marked as
    * verified: [[verify]] reads the definitions it read before.
    * @throws ClickHouseFailure `store-layout` when the table is not what the engine creates; `store-unavailable`
    *   when the server did not answer, and, with the server's code for a table it does not know, when the table is
    *   not there any more: it is looked for again the next time */
  def alone(): Unit = {
    val expected = TableCheck.Expected("incarnation", "incarnation", TableCheck.same(_, ControlTable.incarnationHeld(database)), ControlTable.incarnationHeld(database))
    client.bounded(TableCheck.definitions(List(expected.name)), TableCheck.allowance(List(expected))) { row =>
      val (names, definitions) = (row.texts("names"), row.texts("definitions"))
      if (names.size != definitions.size || names.distinct.size != names.size) throw new UnreadableAnswer("the tables' definitions do not match their names")
      names.zip(definitions).toMap
    } match {
      case Answer.Done(Vector(held)) => held.get(expected.name) match {
        case Some(definition) if expected.same(definition) => ()
        case Some(_) => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
        case None => throw ClickHouseFailure(ClickHouseFailure.Kind.Unavailable, Some(TableCheck.UnknownTable))
      }
      // Longer than the definition the engine makes of this table can be: another table.
      case Answer.Beyond => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
      case other => throw Statements.unavailable(other)
    }
  }
}
/** Which of the engine's two tables a database holds, by their names alone: the answer of
  * [[ClickHouseEngine.laidOut]]. `control` is the log, in which every row of a store is; `incarnation` holds the
  * writers' registrations and no row of a store. Both: what a start leaves. Neither: a database that no start of an
  * engine has touched.
  *
  * The engine makes `incarnation` before `control` and removes neither. So a start that failed between the two
  * leaves `incarnation` alone, over which nothing was ever stored; an `incarnation` that is answered as standing
  * alone was found to be the engine's own. `control` without `incarnation` is left by no
  * statement of the engine, and the server refuses to drop `incarnation` from under a `control` whose constraint
  * names it (its code 630; observed on 26.10.4.207) unless the statement switches that check off
  * (`check_table_dependencies = 0`): the table was dropped so, or `control` was restored apart from it, and the log
  * may hold a store. */
final case class EngineTables(control: Boolean, incarnation: Boolean)

private[clickhouse] object TableCheck {
  /** The most tables one statement asks for: each is a field of its request. */
  private val TablesPerStatement = 256
  /** The most bytes a statement's answer is allowed ([[allowance]]), a mebibyte: tables go into one statement while
    * their allowances together stay within it. A table whose own allowance is more travels alone, with that
    * allowance, which is bounded by what the engine's own statement for a table can be (the server takes a
    * statement of 262 144 bytes: [[RequestLimits]]). */
  val AnswerBudget: Long = 1L << 20
  /** A table to verify: its name, what marks it as verified, whether a definition is the engine's, and the text the
    * engine holds of it, by which the answer's size is allowed. */
  final case class Expected(name: String, known: String, same: String => Boolean, held: String)
  /** What every answer holds beside its tables: `{"names":[],"definitions":[]}` and its line break, with room. */
  private val Framing = 64L
  /** What the answer may hold of one table: twice its name and the text the engine holds of it as JSON writes it,
    * and room for the quotes and the comma of each. */
  private def room(table: Expected): Long = 2L * (table.name.length + io.circe.Json.fromString(table.held).noSpaces.getBytes(java.nio.charset.StandardCharsets.UTF_8).length) + 16
  /** The most bytes the answer to the read of these tables' definitions may be: what the engine expects of them,
    * twice. */
  def allowance(tables: List[Expected]): Long = Framing + tables.map(room).sum
  /** The tables in the statements that read them, in their order: a statement is full at [[TablesPerStatement]]
    * tables, or where one more would take its allowance beyond `budget`. */
  def statements(tables: List[Expected], budget: Long): List[List[Expected]] =
    tables.foldLeft(List.empty[List[Expected]]) {
      case (current :: full, table) if current.size < TablesPerStatement && allowance(table :: current) <= budget => (table :: current) :: full
      case (full, table) => List(table) :: full
    }.reverse.map(_.reverse)
  /** The server's exception code for a table it does not know (UNKNOWN_TABLE). */
  val UnknownTable = 60
  private val Settings = " SETTINGS "
  private val Setting = "([a-z0-9_]+) = ([0-9]+)".r
  /** The granularity of the index: the server adds it to a definition from its own default. */
  private val Granularity = "index_granularity"
  /** A definition as two things: its text before `SETTINGS`, and its settings by name, without the granularity of
    * the index. None when the settings are not names with numbers, which the engine's all are. */
  private def parts(definition: String): Option[(String, Map[String, String])] = definition.lastIndexOf(Settings) match {
    case -1 => Some(definition -> Map.empty)
    case at =>
      val settings = definition.substring(at + Settings.length).split(", ").toList.map { case Setting(name, value) => Some(name -> value); case _ => None }
      Option.when(settings.forall(_.nonEmpty) && settings.flatten.map(_._1).distinct.size == settings.size)(definition.substring(0, at) -> (settings.flatten.toMap - Granularity))
  }
  /** Whether `held`, a definition as the server holds it, is `made`, the definition of a table the engine's statement
    * makes: the same text before the settings, and the same settings with the same values. */
  def same(held: String, made: String): Boolean = parts(held).exists(parts(made).contains)

  /** Which of the engine's two tables the statement's database holds, by their names: one row of two numbers, each
    * 0 or 1, whatever is there ([[ClickHouseEngine.laidOut]]). It reads no table of the engine's. */
  val present: Statement = Statement(
    "SELECT countIf(name = 'control') AS control, countIf(name = 'incarnation') AS incarnation FROM system.tables " +
      "WHERE database = currentDatabase() AND name IN ('control', 'incarnation') FORMAT JSONEachRow",
    Nil, List("max_threads" -> "1"), Payload.Alone)

  /** The definitions of the tables of `names` in the statement's database, as the server holds them: one row of two
    * arrays, for the reason of every framed read of the engine. The three settings fix how the server writes a
    * definition, whatever a profile says: every identifier quoted, by backticks, and no UUID of the table in it.
    * They are the settings under which this statement was answered 200 with another text, of every setting of
    * `system.settings` tried one at a time at other values (2 945 statements on 26.10.4.207; README, "The tables it
    * starts on"). */
  def definitions(names: List[String]): Statement = Statement(
    "SELECT groupArray(name) AS names, groupArray(create_table_query) AS definitions FROM system.tables WHERE database = currentDatabase() AND name IN (" +
      names.indices.map(index => s"{t$index:String}").mkString(", ") + ") FORMAT JSONEachRow",
    names.zipWithIndex.map((name, index) => s"t$index" -> Parameter.Text(name)),
    List("max_threads" -> "1", "show_create_query_identifier_quoting_rule" -> "always", "show_create_query_identifier_quoting_style" -> "Backticks",
      "show_table_uuid_in_table_create_query_if_not_nil" -> "0"), Payload.Alone)
}
