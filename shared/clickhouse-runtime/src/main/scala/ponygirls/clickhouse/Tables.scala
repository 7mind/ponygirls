package ponygirls.clickhouse

/** The two tables of the commit protocol (design 5.1), as statements. `CREATE TABLE IF NOT EXISTS` leaves an existing
  * table as it is: a table made with another bound keeps that bound. */
object ControlTable {
  /** The `not_stale` bound of the design: a block lands only within this many seconds of its unit's opening read. */
  val StaleSeconds = 60
  /** Blocks whose tokens the table remembers (design 5.2, "I2 holds for every block that can still arrive"). */
  val DeduplicationWindow = 100000
  val Registered = "registered"
  val NotStale = "not_stale"
  val Lease = "lease"

  /** Lost when the server restarts: a writer registers again, under a fresh id, before it reads the head. */
  val incarnation: String =
    "CREATE TABLE IF NOT EXISTS incarnation(session String, ok UInt8) ENGINE = Join(ANY, LEFT, session) SETTINGS persistent = 0"

  /** Every version of every transactional row and one header per unit of work: the only commit point. Not partitioned
    * (one block must be one part) and narrow (design 2.7). The server refuses a block whose writer it does not know,
    * whose opening read is older than `staleSeconds`, or whose lease has ended. */
  def control(database: String, staleSeconds: Int): String = {
    require(database.matches(Endpoint.Identifier), "invalid database name")
    require(staleSeconds >= 1 && staleSeconds <= 3600, "invalid stale bound")
    s"""CREATE TABLE IF NOT EXISTS control(
       |  seq UInt64, kind LowCardinality(String), key String, deleted UInt8, body String,
       |  s1 String, s2 String, n1 Int64, n2 Int64, t1 DateTime64(6), a1 Array(String), a2 Array(String),
       |  commit_id String, prev UInt64, void UInt8, writer String, issued_at DateTime64(3), valid_until DateTime64(3),
       |  CONSTRAINT $Registered CHECK joinGet('$database.incarnation', 'ok', writer) = 1,
       |  CONSTRAINT $NotStale CHECK issued_at >= now64(3) - INTERVAL $staleSeconds SECOND,
       |  CONSTRAINT $Lease CHECK valid_until >= now64(3))
       |ENGINE = MergeTree ORDER BY (kind, key, seq)
       |SETTINGS non_replicated_deduplication_window = $DeduplicationWindow, fsync_after_insert = 1, fsync_part_directory = 1,
       |         enable_block_number_column = 1, enable_block_offset_column = 1""".stripMargin
  }
}

/** A column of a staged table besides the four every staged table has. */
enum StagedColumn(val name: String) {
  /** `String`: any text, kept as written. */
  case Text(column: String) extends StagedColumn(column)
  /** `String` with ClickHouse's text index over its lower-cased tokens (design 2.5). */
  case SearchableText(column: String) extends StagedColumn(column)
  /** `Array(Float32)` of exactly `dimension` elements, which the table checks. No vector index (design 2.6). */
  case Vector(column: String, dimension: Int) extends StagedColumn(column)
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
  */
final case class StagedTable(name: String, columns: List[StagedColumn]) {
  require(name.matches(Endpoint.Identifier) && !StagedTable.Reserved.contains(name), "invalid staged table name")
  require(columns.nonEmpty && columns.forall(_.name.matches(Endpoint.Identifier)), "invalid staged column name")
  require((StagedTable.Fixed ++ columns.map(_.name)).distinct.size == StagedTable.Fixed.size + columns.size, "duplicate staged column")
  require(columns.count { case _: StagedColumn.Vector => true; case _ => false } <= 1, "one vector column per staged table")
  columns.foreach { case StagedColumn.Vector(_, dimension) => require(dimension >= 1 && dimension <= 65536, "invalid dimension"); case _ => () }

  def create: String = {
    val declared = columns.map {
      case StagedColumn.Text(column) => s"$column String"
      case StagedColumn.SearchableText(column) => s"$column String"
      case StagedColumn.Vector(column, _) => s"$column Array(Float32)"
    }
    val indexes = columns.collect { case StagedColumn.SearchableText(column) =>
      s"INDEX ${column}_text $column TYPE text(tokenizer = splitByNonAlpha, preprocessor = lower($column))"
    }
    val constraints = columns.collect { case StagedColumn.Vector(column, dimension) => s"CONSTRAINT dimension CHECK length($column) = $dimension" }
    val body = ("namespace String, source String, stage String, ordinal UInt32" :: declared ++ indexes ++ constraints).mkString(", ")
    s"CREATE TABLE IF NOT EXISTS $name($body) ENGINE = MergeTree ORDER BY (namespace, source, stage, ordinal) " +
      s"SETTINGS non_replicated_deduplication_window = ${StagedTable.DeduplicationWindow}, fsync_after_insert = 1, fsync_part_directory = 1"
  }
}
object StagedTable {
  val DeduplicationWindow = 10000
  private val Fixed = List("namespace", "source", "stage", "ordinal")
  private val Reserved = Set("control", "incarnation")
}
