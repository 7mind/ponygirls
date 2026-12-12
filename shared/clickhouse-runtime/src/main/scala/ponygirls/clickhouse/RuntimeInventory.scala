package ponygirls.clickhouse

import java.util.UUID

/** Physical observations for offline admission. These are not snapshot reads or a DDL lock. The caller must fence
  * product writers with an engine unit and repeat the inventory after taking that fence. The client must address the
  * same database as the engine; sharing a name is not a substitute for checking the native database UUID. */
final class RuntimeInventory(client: ClickHouseClient, val database: String, units: UnitLimits) {
  import RuntimeInventory.*
  require(database.matches(Endpoint.Identifier), "invalid database name")

  private def read[A](sql: String, args: List[(String, Parameter)] = Nil, settings: List[(String, String)] = Nil)(decode: Record => A): Vector[A] =
    client.bounded(Statement(sql + " FORMAT JSONEachRow", args, settings, Payload.Alone), AnswerBytes)(decode) match {
      case Answer.Done(rows) => rows
      case other => throw Statements.unavailable(other)
    }

  private def one[A](rows: Vector[A]): A = rows match {
    case Vector(row) => row
    case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
  }

  /** Inspect the read plan rather than a potentially privilege-filtered catalog of row policies. Disable plan
    * optimization so a policy remains a separate filter (and the only non-source steps may be projections).
    * Access rights and row policies changed concurrently by another principal are outside this observation. */
  private def unfiltered(table: String, column: String): Unit = {
    val plan = read(s"EXPLAIN PLAN json = 1, optimize = 0, actions = 1 SELECT $column FROM $table")(_.text("explain"))
    def source(node: io.circe.Json): Boolean = {
      val c = node.hcursor
      val plans = c.get[Option[Vector[io.circe.Json]]]("Plans").toOption
      c.get[String]("Node Type").toOption match {
        case Some("Expression") => plans.exists(_.exists { case Vector(child) => source(child); case _ => false })
        case Some(name) if name.startsWith("ReadFrom") =>
          plans.exists(_.forall(_.isEmpty)) && !c.keys.exists(_.exists(_.toLowerCase(java.util.Locale.ROOT).contains("prewhere")))
        case _ => false
      }
    }
    val proven = io.circe.parser.parse(plan.mkString("\n")).toOption.flatMap(_.asArray).exists {
      case Vector(root) => root.hcursor.downField("Plan").focus.exists(source)
      case _ => false
    }
    if (!proven) throw new CollectionNotPermitted(List(s"unfiltered SELECT ON $table"))
  }

  /** A non-Atomic database cannot identify an empty target across a process restart. */
  def identity(): UUID = one(read("SELECT toString(uuid) AS id FROM system.databases WHERE name = currentDatabase() AND engine = 'Atomic' LIMIT 2") { row =>
    UUID.fromString(row.text("id"))
  }) match {
    case id if id.getMostSignificantBits != 0L || id.getLeastSignificantBits != 0L => id
    case _ => throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
  }

  private def requireGrants(privileges: List[String]): Unit = {
    client.bounded(Collecting.granted(privileges), Statements.OneRowAnswer)(_.whole("result")) match {
      case Answer.Done(Vector(1L)) => ()
      case Answer.Done(Vector(0L)) => throw new CollectionNotPermitted(privileges)
      case other => throw Statements.unavailable(other)
    }
  }

  /** `system.tables` and `system.mutations` with only per-table visibility cannot prove absence. */
  def catalog(allowed: List[StagedTable]): Catalog = {
    requireGrants(List(s"SHOW TABLES ON $database.*", "SELECT ON system.mutations", "SELECT ON system.detached_tables"))
    unfiltered("system.tables", "name")
    unfiltered("system.mutations", "database")
    unfiltered("system.detached_tables", "database")
    val id = identity()
    val all = read(s"SELECT name, create_table_query AS definition FROM system.tables WHERE database = currentDatabase() LIMIT ${MaxTables + 1}",
      settings = TableCheck.definitions(Nil).settings)(r => r.text("name") -> r.text("definition"))
    if (all.size > MaxTables) throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
    val foreign = all.collect { case (name, definition) if !matches(name, definition, allowed) => name }
    val pending = read("SELECT 1 AS pending FROM system.mutations WHERE database = currentDatabase() AND NOT is_done LIMIT 1")(_.whole("pending")).nonEmpty
    val detached = read("SELECT 1 AS detached FROM system.detached_tables WHERE database = currentDatabase() LIMIT 1")(_.whole("detached")).nonEmpty
    Catalog(id, all.map(_._1).sorted, foreign.nonEmpty || pending || detached)
  }

  private def matches(name: String, definition: String, allowed: List[StagedTable]): Boolean = name match {
    case "control" =>
      Set(units.duration.toSeconds.toInt, ControlTable.StaleSeconds).exists(stale =>
        TableCheck.same(definition, ControlTable.controlHeld(database, stale, ControlTable.DeduplicationWindow)))
    case "incarnation" => TableCheck.same(definition, ControlTable.incarnationHeld(database))
    case _ => allowed.find(_.name == name).exists(table => TableCheck.same(definition, table.held(database)))
  }

  /** A policy on an empty MergeTree can disappear from its ReadNothing plan. Prove that no policy can hide
    * transfer markers before writing any, including when control has not yet been created. */
  def requireUnfilteredControl(): Unit = {
    requireGrants(List("SELECT ON system.row_policies", "SHOW ROW POLICIES ON *.*"))
    unfiltered("system.row_policies", "database")
    val policies = read("SELECT 1 AS present FROM system.row_policies WHERE (database = currentDatabase() OR database IN ('', '*')) " +
      "AND table IN ('control', '', '*') LIMIT 1")(_.whole("present"))
    if (policies.nonEmpty) throw new CollectionNotPermitted(List("control without a filtering row policy"))
  }

  /** Physical presence for an exact, catalog-verified MergeTree table. An empty MergeTree reads from NullSource:
    * do not infer physical emptiness from that plan or from a table read potentially filtered by a row policy.
    * Even a physical row without a control header (or with a lightweight delete mask) occupies the target. */
  def occupied(table: String): Boolean = {
    require(table.matches(Endpoint.Identifier), "invalid table name")
    requireGrants(List(s"SHOW TABLES ON $database.$table", "SELECT ON system.parts"))
    unfiltered("system.parts", "rows")
    read("SELECT 1 AS present FROM system.parts WHERE database = currentDatabase() AND table = {table:String} AND active AND rows > 0 LIMIT 1",
      List("table" -> Parameter.Text(table)))(_.whole("present")).nonEmpty
  }

  /** Registration is the only allowed physical write outside the virgin control log. The runtime generates a
    * UUID per registration and writes `ok = 1`, to a nonpersistent Join table. */
  def invalidRegistrations(): Boolean = {
    unfiltered("incarnation", "session")
    read("SELECT 1 AS bad FROM incarnation WHERE ok != 1 OR toString(toUUIDOrZero(session)) != session OR toUUIDOrZero(session) = toUUID('00000000-0000-0000-0000-000000000000') LIMIT 1")(_.whole("bad")).nonEmpty
  }

  /** One bounded page of physical stage coordinates, including stages without a committed name. */
  def stages(table: StagedTable, after: Option[Coordinates], limit: Int): Vector[Coordinates] = {
    require(limit > 0 && limit <= MaxStagePage, "invalid inventory page size")
    if (!occupied(table.name)) return Vector.empty
    unfiltered(s"`${table.name}`", "stage")
    val (condition, args) = after.fold("" -> List.empty[(String, Parameter)])(a =>
      " WHERE (source, stage, namespace) > ({s:String}, {i:String}, {n:String})" ->
        List("s" -> Parameter.Text(a.source), "i" -> Parameter.Text(a.stage), "n" -> Parameter.Text(a.namespace)))
    read(s"SELECT source, stage, namespace FROM `${table.name}`$condition GROUP BY source, stage, namespace ORDER BY source, stage, namespace LIMIT $limit",
      args, List("optimize_aggregation_in_order" -> "1", "apply_deleted_mask" -> "0"))(r => Coordinates(r.text("namespace"), r.text("source"), r.text("stage")))
  }

  /** True when a physical control row does not belong to a block under this caller's transfer protocol. A void
    * header is the runtime's own resolution record and does not authorize any event rows. */
  def foreignControl(events: Set[String], at: Long): Boolean = {
    require(events.nonEmpty, "missing control event kinds")
    unfiltered("control", "kind")
    val params = events.toList.sorted.zipWithIndex.map((name, i) => s"k$i" -> Parameter.Text(name))
    val kinds = params.map((name, _) => s"{$name:String}").mkString(", ")
    val known = s"(SELECT seq, commit_id FROM control WHERE kind IN ($kinds) AND seq <= {h:UInt64} AND NOT deleted)"
    read(s"SELECT 1 AS foreign FROM control WHERE seq > {h:UInt64} OR ((kind != '${Rows.HeaderKind}' OR NOT void) AND (seq, commit_id) NOT IN $known) LIMIT 1",
      ("h" -> Parameter.Whole(at)) :: params, List("apply_deleted_mask" -> "0"))(_.whole("foreign")).nonEmpty
  }

  def current(): Option[Commit] = read(s"SELECT seq, commit_id FROM control WHERE kind = '${Rows.HeaderKind}' ORDER BY key DESC LIMIT 1")(commit).headOption

  /** The immutable event row has the same physical sequence and commit id as its block's header, even after the
    * header is collected. Callers must never overwrite that logical key. Duplicate events are not witnesses. */
  def event(kind: String, key: String, at: Long): Commit = one(read(
    "SELECT seq, commit_id FROM control WHERE kind = {k:String} AND key = {v:String} AND seq <= {h:UInt64} AND deleted = 0 LIMIT 2",
    List("k" -> Parameter.Text(kind), "v" -> Parameter.Text(key), "h" -> Parameter.Whole(at)))(commit))

  private def commit(row: Record): Commit = {
    val result = Commit(row.whole("seq"), row.text("commit_id"))
    if (result.sequence <= 0L || result.id.isEmpty) throw ClickHouseFailure(ClickHouseFailure.Kind.Layout)
    result
  }
}
object RuntimeInventory {
  final case class Catalog(identity: UUID, names: Vector[String], unexpected: Boolean)
  final case class Coordinates(namespace: String, source: String, stage: String)
  final case class Commit(sequence: Long, id: String)
  val MaxStagePage = 256
  private val MaxTables = 1024
  private val AnswerBytes = 2L * 1024 * 1024
}
